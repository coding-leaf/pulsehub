package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.RadarDigestDeliverResponse;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.api.dto.RadarTrackFromEventResponse;
import com.pulsehub.api.api.dto.RadarWorkspaceResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.RadarSyncPublisher;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.notification.WebhookClient;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.SecretBox;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

class RadarWorkspaceServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AuthenticatedUser user = new AuthenticatedUser("usr_1", "a@b.com", "user", "beta_free");

    private RadarWorkspaceService createService(
            RadarRuleRepository radarRepo,
            DeliveryLogRepository deliveryRepo,
            EventRepository eventRepo,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher syncPublisher,
            AiRpcClient aiRpcClient
    ) {
        PulseHubProperties props = new PulseHubProperties(
                "0.1.0", "test", "nosql",
                "http://127.0.0.1:8080", "http://127.0.0.1:5173",
                List.of("http://127.0.0.1:5173"),
                new PulseHubProperties.SecurityProperties("test-jwt-secret-key-32-bytes-minimum", 86400L, "", "", ""),
                null,
                new PulseHubProperties.WebhookProperties(false),
                null
        );
        return new RadarWorkspaceService(
                radarRepo,
                deliveryRepo,
                eventRepo,
                mock(NotificationChannelRepository.class),
                mock(UserRepository.class),
                mongoTemplate,
                quotaService,
                rateLimiter,
                syncPublisher,
                aiRpcClient,
                new SecretBox(props),
                mock(MailSender.class),
                mock(WebhookClient.class),
                props,
                objectMapper
        );
    }

    @Test
    void listRadarsComputesUnreadAndTotalCountsInSingleProjectionQuery() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        RadarWorkspaceService service = createService(
                radarRepo, mock(DeliveryLogRepository.class), eventRepo,
                mongoTemplate, mock(QuotaService.class), mock(SlidingWindowRateLimiter.class),
                mock(RadarSyncPublisher.class), mock(AiRpcClient.class)
        );

        Instant viewedAt = Instant.now().minus(1, ChronoUnit.HOURS);
        RadarRuleDocument r1 = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "雷达一", List.of("核电"), List.of(),
                "核电", List.of(), null, 0.62, true, "evt_1", viewedAt, Instant.now(),
                new RadarRuleDocument.RadarDigestSnapshot(
                        "dig_1", "阶段综述摘要", List.of(), List.of(), 2, List.of("evt_1"), Instant.now()
                ),
                Instant.now(), Instant.now(), "0.5"
        );
        when(radarRepo.findByUserIdOrderByCreatedAtDesc("usr_1")).thenReturn(List.of(r1));

        Document d1 = new Document("radar_id", "rad_1")
                .append("event_id", "evt_1")
                .append("created_at", Date.from(viewedAt.minusSeconds(60)))
                .append("read_at", Date.from(viewedAt));
        Document d2 = new Document("radar_id", "rad_1")
                .append("event_id", "evt_2")
                .append("created_at", Date.from(viewedAt.plusSeconds(120)))
                .append("read_at", null);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(d1, d2));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(
                        sampleEvent("evt_1", "passed", "国产核电新机组开工"),
                        sampleEvent("evt_2", "passed", "核电审批提速")
                ));

        List<RadarResponse> list = service.listRadars("usr_1");
        assertThat(list).hasSize(1);
        assertThat(list.get(0).totalMatchedCount()).isEqualTo(2);
        assertThat(list.get(0).unreadCount()).isEqualTo(1);
        assertThat(list.get(0).originClusterId()).isEqualTo("evt_1");
        assertThat(list.get(0).latestDigestSummary()).isEqualTo("阶段综述摘要");
    }

    @Test
    void trackFromEventEnforcesSafetyIdempotencyBeforeQuotaAndCreatesAnchorLog() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        QuotaService quotaService = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        RadarSyncPublisher publisher = mock(RadarSyncPublisher.class);
        RadarWorkspaceService service = createService(
                radarRepo, deliveryRepo, eventRepo, mongoTemplate,
                quotaService, limiter, publisher, mock(AiRpcClient.class)
        );

        // 1. Blocked/missing event -> 404 without charging rate limit or quota
        when(eventRepo.findByEventIdAndSafetyStatus("evt_blocked", SafetyStatus.PASSED.getValue()))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.trackFromEvent(user, "evt_blocked"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.EVENT_NOT_FOUND);
        verify(limiter, never()).checkAllowed(any(), any());

        EventDocument passedEvent = sampleEvent("evt_1", "passed", "国产核电新机组正式开工建设");
        when(eventRepo.findByEventIdAndSafetyStatus("evt_1", SafetyStatus.PASSED.getValue()))
                .thenReturn(Optional.of(passedEvent));

        // 2. Idempotent hit BEFORE rate limit or radar count quota
        RadarRuleDocument existing = new RadarRuleDocument(
                "id1", "rad_existing", "usr_1", "usr_1", "国产核电新机组正式开工建设",
                List.of("装机容量"), List.of(), "query", List.of(), null, 0.62, true,
                "evt_1", null, Instant.now(), null, Instant.now(), Instant.now(), "0.5"
        );
        when(radarRepo.findByUserIdAndOriginClusterId("usr_1", "evt_1")).thenReturn(Optional.of(existing));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(new Document("created_at", new Date()).append("read_at", null)));

        RadarTrackFromEventResponse idempotentResp = service.trackFromEvent(user, "evt_1");
        assertThat(idempotentResp.alreadyTracked()).isTrue();
        assertThat(idempotentResp.radar().radarId()).isEqualTo("rad_existing");
        verify(limiter, never()).checkAllowed(any(), any());
        verify(radarRepo, never()).save(any());

        // 3. First time tracking -> creates radar + anchor delivery log + publishes sync
        when(radarRepo.findByUserIdAndOriginClusterId("usr_1", "evt_1")).thenReturn(Optional.empty());
        when(radarRepo.countByUserId("usr_1")).thenReturn(1L);
        when(quotaService.getRadarLimit("beta_free")).thenReturn(10);
        when(radarRepo.save(any(RadarRuleDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        RadarTrackFromEventResponse createdResp = service.trackFromEvent(user, "evt_1");
        assertThat(createdResp.alreadyTracked()).isFalse();
        assertThat(createdResp.radar().originClusterId()).isEqualTo("evt_1");
        assertThat(createdResp.radar().channelKeys()).isEmpty();
        assertThat(createdResp.radar().minMatchScore()).isEqualTo(0.62);
        assertThat(createdResp.radar().unreadCount()).isEqualTo(0);
        assertThat(createdResp.radar().totalMatchedCount()).isEqualTo(1);

        ArgumentCaptor<DeliveryLogDocument> anchorCaptor = ArgumentCaptor.forClass(DeliveryLogDocument.class);
        verify(deliveryRepo).save(anchorCaptor.capture());
        DeliveryLogDocument anchor = anchorCaptor.getValue();
        assertThat(anchor.channelType()).isEqualTo("in_app");
        assertThat(anchor.readAt()).isNotNull();
        assertThat(anchor.matchScore()).isEqualTo(1.0);
        assertThat(anchor.matchedTerms()).containsExactly("源事件锚点");
        assertThat(anchor.idempotencyKey()).endsWith(":evt_1:in_app:origin");

        verify(limiter).checkAllowed(RateLimitPolicies.RADAR_CREATE, "usr_1");
        verify(publisher).publishRadarSync(any());
    }

    @Test
    void getWorkspaceFiltersUnpassedEventsAndBuilds7DayActivity() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        RadarWorkspaceService service = createService(
                radarRepo, mock(DeliveryLogRepository.class), eventRepo,
                mongoTemplate, mock(QuotaService.class), mock(SlidingWindowRateLimiter.class),
                mock(RadarSyncPublisher.class), mock(AiRpcClient.class)
        );

        Instant viewedAt = Instant.now().minus(2, ChronoUnit.HOURS);
        RadarRuleDocument radar = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "核电追踪", List.of("核电"), List.of(),
                "核电", List.of(), null, 0.62, true, "evt_1", viewedAt, Instant.now(),
                null, Instant.now(), Instant.now(), "0.5"
        );
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(radar));

        Instant afterViewed = viewedAt.plus(30, ChronoUnit.MINUTES);
        Instant beforeViewed = viewedAt.minus(30, ChronoUnit.MINUTES);
        DeliveryLogDocument logPassedNew = new DeliveryLogDocument(
                "d1", "dlv_1", "k1", "usr_1", "rad_1", "核电追踪", "evt_1", "标题1", "导语1",
                "business_industry", "in_app", 0.91, List.of("核电"), "sent", null, 1, null,
                afterViewed, afterViewed, "0.5"
        );
        DeliveryLogDocument logUnpassed = new DeliveryLogDocument(
                "d2", "dlv_2", "k2", "usr_1", "rad_1", "核电追踪", "evt_blocked", "违规标题", "违规",
                "business_industry", "in_app", 0.85, List.of("核电"), "sent", null, 1, null,
                beforeViewed, beforeViewed, "0.5"
        );
        when(mongoTemplate.find(any(Query.class), eq(DeliveryLogDocument.class)))
                .thenReturn(List.of(logPassedNew, logUnpassed));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(
                        new Document("event_id", "evt_1").append("created_at", Date.from(afterViewed)).append("read_at", null),
                        new Document("event_id", "evt_blocked").append("created_at", Date.from(beforeViewed)).append("read_at", Date.from(viewedAt))
                ));

        EventDocument passedEvt1 = sampleEvent("evt_1", "passed", "国产核电新机组开工");
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(passedEvt1));

        RadarWorkspaceResponse workspace = service.getWorkspace(user, "rad_1", 100);
        assertThat(workspace.items()).hasSize(1);
        assertThat(workspace.items().get(0).eventId()).isEqualTo("evt_1");
        assertThat(workspace.items().get(0).isNew()).isTrue();
        assertThat(workspace.originEvent()).isNotNull();
        assertThat(workspace.originEvent().eventId()).isEqualTo("evt_1");
        assertThat(workspace.unreadCount()).isEqualTo(1);
        assertThat(workspace.totalMatchedCount()).isEqualTo(1);
        assertThat(workspace.activity7d()).hasSize(7);
    }

    @Test
    void markViewedUpdatesRadarAndUnreadInAppLogs() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        RadarWorkspaceService service = createService(
                radarRepo, mock(DeliveryLogRepository.class), eventRepo,
                mongoTemplate, mock(QuotaService.class), mock(SlidingWindowRateLimiter.class),
                mock(RadarSyncPublisher.class), mock(AiRpcClient.class)
        );
        RadarRuleDocument radar = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "核电", List.of(), List.of(),
                "核电", List.of(), null, 0.62, true, null, Instant.now(), Instant.now(), "0.5"
        );
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(radar));

        service.markViewed(user, "rad_1");
        verify(mongoTemplate).updateFirst(any(Query.class), any(Update.class), eq(RadarRuleDocument.class));
        verify(mongoTemplate).updateMulti(any(Query.class), any(Update.class), eq(DeliveryLogDocument.class));
    }

    @Test
    void generateDigestChecksCacheBeforeQuotaDeductionAndCallsRpcWhenForcedOrStale() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        QuotaService quotaService = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        AiRpcClient aiRpcClient = mock(AiRpcClient.class);
        RadarWorkspaceService service = createService(
                radarRepo, mock(DeliveryLogRepository.class), eventRepo,
                mongoTemplate, quotaService, limiter, mock(RadarSyncPublisher.class), aiRpcClient
        );

        RadarRuleDocument.RadarDigestSnapshot cachedSnapshot = new RadarRuleDocument.RadarDigestSnapshot(
                "dig_cached", "已缓存综述", List.of(), List.of(), 1, List.of("evt_1"), Instant.now()
        );
        RadarRuleDocument radar = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "核电", List.of("核电"), List.of(),
                "核电", List.of(), null, 0.62, true, "evt_1", null, Instant.now(),
                cachedSnapshot, Instant.now(), Instant.now(), "0.5"
        );
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(radar));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(new Document("event_id", "evt_1")));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(sampleEvent("evt_1", "passed", "国产核电")));

        // 1. Cache hit -> ZERO rate limit, ZERO quota deduction, ZERO RPC
        RadarDigestResponse cached = service.generateDigest(user, "rad_1", false);
        assertThat(cached.cached()).isTrue();
        assertThat(cached.digestId()).isEqualTo("dig_cached");
        verify(limiter, never()).checkAllowed(any(), any());
        verify(quotaService, never()).consume(any(), any(), any());
        verify(aiRpcClient, never()).requestRadarDigest(any());

        // 2. Force = true -> charges quota + calls RPC
        RadarDigestResponse fresh = new RadarDigestResponse(
                "dig_new", "新生成综述", List.of(), List.of(), 1, List.of("evt_1"), false, Instant.now()
        );
        when(aiRpcClient.requestRadarDigest(any())).thenReturn(fresh);

        RadarDigestResponse forcedResp = service.generateDigest(user, "rad_1", true);
        assertThat(forcedResp.cached()).isFalse();
        assertThat(forcedResp.digestId()).isEqualTo("dig_new");
        verify(limiter).checkAllowed(RateLimitPolicies.RADAR_DIGEST, "usr_1");
        verify(quotaService).consume("usr_1", "beta_free", QuotaMetric.RADAR_DIGESTS);
        verify(aiRpcClient).requestRadarDigest(any());
    }

    @Test
    void cachedDigestPropagatesCitationEventIdWithClusterAndKeyChangeFallbacks() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        RadarWorkspaceService service = createService(
                radarRepo, mock(DeliveryLogRepository.class), eventRepo,
                mongoTemplate, mock(QuotaService.class), mock(SlidingWindowRateLimiter.class),
                mock(RadarSyncPublisher.class), mock(AiRpcClient.class)
        );
        RadarRuleDocument.RadarDigestSnapshot snapshot = new RadarRuleDocument.RadarDigestSnapshot(
                "dig_cit",
                "汇总摘要",
                List.of(new RadarRuleDocument.RadarDigestSnapshot.DigestKeyChange("变化3", "evt_3", "A3-S1")),
                List.of(
                        new EventDocument.Citation("A1-S1", "art_1", "https://example.com/1", "IT之家", "报道1", "摘录1", "evt_1"),
                        new EventDocument.Citation("A2-S1", "art_2", "https://example.com/2", "量子位", "报道2", "摘录2", null, "evt_2"),
                        new EventDocument.Citation("A3-S1", "art_3", "https://example.com/3", "36氪", "报道3", "摘录3")
                ),
                3,
                List.of("evt_1", "evt_2", "evt_3"),
                Instant.now()
        );
        RadarRuleDocument radar = new RadarRuleDocument(
                "id1", "rad_cit", "usr_1", "usr_1", "科技雷达", List.of("AI"), List.of(),
                "AI", List.of(), null, 0.62, true, null, null, Instant.now(), snapshot,
                Instant.now(), Instant.now(), "0.5"
        );
        when(radarRepo.findByRadarIdAndUserId("rad_cit", "usr_1")).thenReturn(Optional.of(radar));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(
                        new Document("event_id", "evt_1"),
                        new Document("event_id", "evt_2"),
                        new Document("event_id", "evt_3")
                ));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(
                        sampleEvent("evt_1", "passed", "事件1"),
                        sampleEvent("evt_2", "passed", "事件2"),
                        sampleEvent("evt_3", "passed", "事件3")
                ));

        RadarDigestResponse cached = service.generateDigest(user, "rad_cit", false);
        assertThat(cached.cached()).isTrue();
        assertThat(cached.citations()).hasSize(3);
        assertThat(cached.citations().get(0).eventId()).isEqualTo("evt_1");
        assertThat(cached.citations().get(1).eventId()).isEqualTo("evt_2");
        assertThat(cached.citations().get(2).eventId()).isEqualTo("evt_3");
    }

    @Test
    void deriveKeywordsAndNameForUsCorePceEventFiltersNoiseAndPreservesFullTitle() {
        String pceTitle = "美国10月核心PCE同比升至3.3%创2023年11月以来新高，整体PCE反弹至3.8%";
        String pceSummary = "美国商务部公布10月个人消费支出物价指数，核心PCE同比升至3.3%，通胀压力反弹引发市场对美联储货币政策路径的重新评估。";
        EventDocument pceEvent = new EventDocument(
                null, "evt_pce", "evt_pce", "business_industry", pceTitle, pceSummary, null,
                List.of(
                        new EventDocument.KeyMetric("10月PCE同比", "3.8%", "整体PCE", "A1-S1"),
                        new EventDocument.KeyMetric("10月核心PCE同比", "3.3%", "核心PCE", "A1-S1"),
                        new EventDocument.KeyMetric("10月核心PCE环比", "0.3%", "核心PCE环比", "A1-S2"),
                        new EventDocument.KeyMetric("核心PCE同比前值", "3.1%", "前值", "A1-S2"),
                        new EventDocument.KeyMetric("数据发布时点", "2026-12-10", "发布日期", "A1-S3")
                ),
                List.of(), List.of(), List.of(), List.of("财联社"), 2, 2,
                "passed", true, 92.0, Instant.now(), Instant.now(), "0.5"
        );

        // Full 44-char title is preserved without 40-char cutoff
        String radarName = RadarWorkspaceService.deriveRadarName(pceEvent.title());
        assertThat(radarName).isEqualTo(pceTitle);
        assertThat(radarName).endsWith("3.8%");

        List<String> keywords = RadarWorkspaceService.deriveKeywords(pceEvent);
        assertThat(keywords).hasSizeLessThanOrEqualTo(8);
        assertThat(keywords).contains("PCE", "核心PCE", "通胀", "美联储");
        assertThat(keywords).doesNotContain(
                "10", "美国", "月核心", "数据发布时点", "3.3%", "3.8%", "2023", "11月",
                "同比", "环比", "新高", "年来", "10月PCE同比", "10月核心PCE同比"
        );

        // Even with an empty summary, metric fallback must never inject generic/date-polluted labels
        EventDocument titleOnlyPce = new EventDocument(
                null, "evt_pce_2", "evt_pce_2", "business_industry", pceTitle, "", null,
                pceEvent.keyMetrics(),
                List.of(), List.of(), List.of(), List.of("财联社"), 1, 1,
                "passed", true, 90.0, Instant.now(), Instant.now(), "0.5"
        );
        List<String> titleOnlyKeywords = RadarWorkspaceService.deriveKeywords(titleOnlyPce);
        assertThat(titleOnlyKeywords).containsExactly("PCE", "核心PCE");
    }

    @Test
    void deriveKeywordsCapturesDomainAcronymsMixedCompoundsAndCompoundEntities() {
        EventDocument techEvent = new EventDocument(
                null, "evt_tech", "evt_tech", "tech_ai",
                "Meta发布AI眼镜Muse，搭载NVIDIA芯片并接入OpenAI模型",
                "欧洲央行与美联储关注人工智能算力投资，中国芯片产业链加速迭代。",
                null,
                List.of(
                        new EventDocument.KeyMetric("合作主体", "Meta", "硬件方", "A1-S1"),
                        new EventDocument.KeyMetric("施压主体", "监管机构", "审查方", "A1-S2"),
                        new EventDocument.KeyMetric("发布时间", "2026-12", "时间", "A1-S3"),
                        new EventDocument.KeyMetric("统计周期", "季度", "周期", "A1-S3")
                ),
                List.of(), List.of(), List.of(), List.of("IT之家"), 2, 2,
                "passed", true, 85.0, Instant.now(), Instant.now(), "0.5"
        );

        List<String> techKeywords = RadarWorkspaceService.deriveKeywords(techEvent);
        assertThat(techKeywords).contains("Meta", "Muse", "NVIDIA", "OpenAI", "AI眼镜");
        assertThat(techKeywords).doesNotContain("合作主体", "施压主体", "发布时间", "统计周期", "美国", "中国");

        EventDocument macroEvent = new EventDocument(
                null, "evt_macro", "evt_macro", "business_industry",
                "Fed关注GDP与CPI增速，欧洲央行和美联储同步评估通胀风险",
                "市场讨论中国芯片供应链与欧洲央行货币政策。",
                null, List.of(), List.of(), List.of(), List.of(), List.of("财联社"), 2, 2,
                "passed", true, 84.0, Instant.now(), Instant.now(), "0.5"
        );
        List<String> macroKeywords = RadarWorkspaceService.deriveKeywords(macroEvent);
        assertThat(macroKeywords).contains("Fed", "GDP", "CPI", "欧洲央行", "美联储", "通胀");
        assertThat(macroKeywords).doesNotContain("美国", "中国", "欧洲", "市场", "同比", "环比", "数据", "报告");
    }

    @Test
    void deriveRadarNameTruncatesCleanlyAtSixtyCharsWithoutDanglingPunctuation() {
        String exactlySixty = "A".repeat(60);
        assertThat(RadarWorkspaceService.deriveRadarName(exactlySixty)).hasSize(60);

        // 59 chars + '，' at index 59 + overflow -> trailing comma must be stripped cleanly
        String prefix59 = "美联储关注核心通胀走势，".repeat(4) + "市场关注货币政策与调整";
        String danglingCommaTitle = prefix59 + "，后续政策仍待观察";
        assertThat(danglingCommaTitle.charAt(59)).isEqualTo('，');
        String truncated = RadarWorkspaceService.deriveRadarName(danglingCommaTitle);
        assertThat(truncated).isEqualTo(prefix59);
        assertThat(truncated).doesNotEndWith("，");
        assertThat(truncated).endsWith("调整");

        // Decimal cut right after dot ("3.") before fractional digit ('8') -> strips dangling dot
        String danglingDecimalTitle = "A".repeat(58) + "3.8%增长";
        assertThat(RadarWorkspaceService.deriveRadarName(danglingDecimalTitle)).isEqualTo("A".repeat(58) + "3");
    }

    @Test
    void isNoiseKeywordRejectsNumbersDatesMetadataAndStandaloneStopwordsWhileAllowingCompoundEntities() {
        assertThat(RadarWorkspaceService.isNoiseKeyword(null)).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("  ")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("A")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("A".repeat(33))).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("10")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("2023")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("3.3%")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("11月")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("月核心")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("年来")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("数据发布时点")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("发布时间")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("统计周期")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("合作主体")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("施压主体")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("美国")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("中国")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("市场")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("同比")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("新高")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("数据")).isTrue();
        assertThat(RadarWorkspaceService.isNoiseKeyword("报告")).isTrue();

        assertThat(RadarWorkspaceService.isNoiseKeyword("美联储")).isFalse();
        assertThat(RadarWorkspaceService.isNoiseKeyword("欧洲央行")).isFalse();
        assertThat(RadarWorkspaceService.isNoiseKeyword("中国芯片")).isFalse();
        assertThat(RadarWorkspaceService.isNoiseKeyword("PCE")).isFalse();
        assertThat(RadarWorkspaceService.isNoiseKeyword("核心PCE")).isFalse();
        assertThat(RadarWorkspaceService.isNoiseKeyword("Muse")).isFalse();
        assertThat(RadarWorkspaceService.isNoiseKeyword("Meta")).isFalse();
    }

    @Test
    void deliverDigestToChannelsSendsCleanChineseSummaryAndRecordsDailyIdempotency() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        QuotaService quotaService = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        RadarSyncPublisher syncPublisher = mock(RadarSyncPublisher.class);
        AiRpcClient aiRpcClient = mock(AiRpcClient.class);
        MailSender mailSender = mock(MailSender.class);
        WebhookClient webhookClient = mock(WebhookClient.class);

        PulseHubProperties props = new PulseHubProperties(
                "0.1.0", "test", "nosql",
                "http://127.0.0.1:8080", "http://127.0.0.1:5173",
                List.of("http://127.0.0.1:5173"),
                new PulseHubProperties.SecurityProperties("test-jwt-secret-key-32-bytes-minimum", 86400L, "", "", ""),
                null,
                new PulseHubProperties.WebhookProperties(false),
                null
        );
        SecretBox secretBox = new SecretBox(props);
        RadarWorkspaceService service = new RadarWorkspaceService(
                radarRepo, deliveryRepo, eventRepo, channelRepo, userRepo,
                mongoTemplate, quotaService, limiter, syncPublisher, aiRpcClient,
                secretBox, mailSender, webhookClient, props, objectMapper
        );

        RadarRuleDocument radar = new RadarRuleDocument(
                "id1", "rad_sched", "usr_1", "usr_1", "核电雷达", List.of("核电"), List.of(),
                "核电", List.of(), null, 0.62, true, "evt_1", null, null,
                new RadarRuleDocument.RadarDigestSnapshot(
                        "dig_1",
                        "近期核电项目密集推进 [A1-S1]。",
                        List.of(new RadarRuleDocument.RadarDigestSnapshot.DigestKeyChange("华龙一号并网 [A1-S1]", "evt_1", "A1-S1")),
                        List.of(), 1, List.of("evt_1"), Instant.now()
                ),
                true, "08:00", null, Instant.now(), Instant.now(), "0.8"
        );

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(new Document("event_id", "evt_1")));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq(SafetyStatus.PASSED.getValue())))
                .thenReturn(List.of(sampleEvent("evt_1", "passed", "核电新进展")));
        when(userRepo.findByUserId("usr_1")).thenReturn(Optional.of(
                new UserDocument("u1", "usr_1", "usr_1", "alice@example.com", "Alice", "hash",
                        "user", "beta_free", List.of(), null, "active", Instant.now(), Instant.now(), "0.7")
        ));

        NotificationChannelDocument inApp = new NotificationChannelDocument(
                "c0", "chn_inapp", "usr_1", "usr_1", "in_app", "站内", "", "", true, true, Instant.now(), Instant.now(), "0.3"
        );
        NotificationChannelDocument emailCh = new NotificationChannelDocument(
                "c1", "chn_email", "usr_1", "usr_1", "email", "邮箱",
                "a***@example.com", secretBox.encrypt("alice@example.com"), true, true, Instant.now(), Instant.now(), "0.3"
        );
        when(channelRepo.findByUserIdAndEnabledTrueOrderByCreatedAtAsc("usr_1"))
                .thenReturn(List.of(inApp, emailCh));
        when(deliveryRepo.existsByIdempotencyKey(any())).thenReturn(false);
        when(mailSender.send(any())).thenReturn(new MailSender.MailSendResult(true, "ok"));

        RadarDigestDeliverResponse res = service.deliverDigestToChannels(radar, false);
        assertThat(res.deliveredChannels()).isEqualTo(1);
        assertThat(res.skippedChannels()).isEqualTo(0);
        assertThat(res.digest()).isNotNull();

        ArgumentCaptor<MailSender.MailMessage> mailCaptor = ArgumentCaptor.forClass(MailSender.MailMessage.class);
        verify(mailSender).send(mailCaptor.capture());
        assertThat(mailCaptor.getValue().textBody()).doesNotContain("[A1-S1]");
        assertThat(mailCaptor.getValue().textBody()).contains("近期核电项目密集推进");

        ArgumentCaptor<DeliveryLogDocument> logCaptor = ArgumentCaptor.forClass(DeliveryLogDocument.class);
        verify(deliveryRepo).save(logCaptor.capture());
        assertThat(logCaptor.getValue().idempotencyKey()).startsWith("digest:rad_sched:");
        assertThat(logCaptor.getValue().channelConfigId()).isEqualTo("chn_email");
        assertThat(logCaptor.getValue().status()).isEqualTo("sent");
    }

    private static EventDocument sampleEvent(String eventId, String safetyStatus, String title) {
        return new EventDocument(
                null, eventId, eventId, "business_industry", title, "客观导语", null,
                List.of(new EventDocument.KeyMetric("装机容量", "1200MW", "单台机组", "A1-S1")),
                List.of(), List.of(), List.of(), List.of("求是网"), 2, 2,
                safetyStatus, true, 88.5, Instant.now(), Instant.now(), "0.5"
        );
    }
}
