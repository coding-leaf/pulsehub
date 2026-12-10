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
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.api.dto.RadarTrackFromEventResponse;
import com.pulsehub.api.api.dto.RadarWorkspaceResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.RadarSyncPublisher;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.security.AuthenticatedUser;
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
        return new RadarWorkspaceService(
                radarRepo, deliveryRepo, eventRepo, mongoTemplate,
                quotaService, rateLimiter, syncPublisher, aiRpcClient, objectMapper
        );
    }

    @Test
    void listRadarsComputesUnreadAndTotalCountsInSingleProjectionQuery() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        RadarWorkspaceService service = createService(
                radarRepo, mock(DeliveryLogRepository.class), mock(EventRepository.class),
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
                .append("created_at", Date.from(viewedAt.minusSeconds(60)))
                .append("read_at", Date.from(viewedAt));
        Document d2 = new Document("radar_id", "rad_1")
                .append("created_at", Date.from(viewedAt.plusSeconds(120)))
                .append("read_at", null);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(d1, d2));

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
        assertThat(createdResp.radar().unreadCount()).isEqualTo(1);
        assertThat(createdResp.radar().totalMatchedCount()).isEqualTo(1);

        ArgumentCaptor<DeliveryLogDocument> anchorCaptor = ArgumentCaptor.forClass(DeliveryLogDocument.class);
        verify(deliveryRepo).save(anchorCaptor.capture());
        DeliveryLogDocument anchor = anchorCaptor.getValue();
        assertThat(anchor.channelType()).isEqualTo("in_app");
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
                        new Document("created_at", Date.from(afterViewed)).append("read_at", null),
                        new Document("created_at", Date.from(beforeViewed)).append("read_at", Date.from(viewedAt))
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
        assertThat(workspace.totalMatchedCount()).isEqualTo(2);
        assertThat(workspace.activity7d()).hasSize(7);
    }

    @Test
    void markViewedUpdatesRadarAndUnreadInAppLogs() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        RadarWorkspaceService service = createService(
                radarRepo, mock(DeliveryLogRepository.class), mock(EventRepository.class),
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

    private static EventDocument sampleEvent(String eventId, String safetyStatus, String title) {
        return new EventDocument(
                null, eventId, eventId, "business_industry", title, "客观导语", null,
                List.of(new EventDocument.KeyMetric("装机容量", "1200MW", "单台机组", "A1-S1")),
                List.of(), List.of(), List.of(), List.of("求是网"), 2, 2,
                safetyStatus, true, 88.5, Instant.now(), Instant.now(), "0.5"
        );
    }
}
