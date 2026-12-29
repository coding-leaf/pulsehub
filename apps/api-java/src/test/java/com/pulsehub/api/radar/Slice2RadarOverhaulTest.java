package com.pulsehub.api.radar;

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
import com.pulsehub.api.api.dto.RadarPatchRequest;
import com.pulsehub.api.api.dto.RadarPreviewRequest;
import com.pulsehub.api.api.dto.RadarPreviewResponse;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.api.dto.RadarTemplateListResponse;
import com.pulsehub.api.api.dto.RadarUpsertRequest;
import com.pulsehub.api.api.dto.RadarWorkspaceResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.RadarSyncPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.notification.ExternalNotificationDispatcher;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.notification.NotificationInboxService;
import com.pulsehub.api.notification.RadarMatchDeliveryService;
import com.pulsehub.api.notification.WebhookClient;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.SecretBox;
import com.pulsehub.api.service.RadarDigestService;
import com.pulsehub.api.service.RadarPreviewService;
import com.pulsehub.api.service.RadarService;
import com.pulsehub.api.service.RadarTermAnalyzer;
import com.pulsehub.api.service.RadarWorkspaceService;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

class Slice2RadarOverhaulTest {

    private static final PulseHubProperties PROPS = new PulseHubProperties(
            "0.1.0", "test", "nosql",
            "http://127.0.0.1:8080", "http://127.0.0.1:5173",
            List.of("http://127.0.0.1:5173"),
            new PulseHubProperties.SecurityProperties("test-jwt-secret-key-32-bytes-minimum", 86400L, "", "", ""),
            null,
            new PulseHubProperties.WebhookProperties(false),
            null
    );

    private final AuthenticatedUser user = new AuthenticatedUser("usr_1", "u@pulsehub.local", "user", "beta_free");

    @Test
    void templatesReturnSixCuratedStarterTemplates() {
        RadarPreviewService service = new RadarPreviewService((MongoTemplate) null, null);
        RadarTemplateListResponse list = service.listTemplates();
        assertThat(list.items()).hasSize(6);
        assertThat(list.items()).extracting("name").containsExactly(
                "AI 大模型与算力前沿",
                "半导体与芯片产业链",
                "宏观政策与货币动向",
                "新能源汽车与智能驾驶",
                "重点科技公司财报与并购",
                "全球地缘与供应链风险"
        );
        Set<String> canonicalChannels = Set.of(
                "ai_tech", "business_industry", "policy_macro", "global_pulse", "general_hot"
        );
        assertThat(list.items()).allSatisfy(t -> {
            assertThat(t.templateId()).isNotBlank();
            assertThat(t.semanticQuery()).isNotBlank();
            assertThat(t.channelKeys()).isNotEmpty();
            assertThat(t.channelKeys()).allMatch(canonicalChannels::contains);
            assertThat(t.minMatchScore()).isBetween(0.40, 0.95);
            assertThat(t.digestScheduleTime()).matches("^([01]\\d|2[0-3]):[0-5]\\d$");
        });
    }

    @Test
    void previewFiltersIgnoredTermsWeightsEntitiesAndExcludesBlockedEvents() {
        MongoTemplate mongo = mock(MongoTemplate.class);
        Instant now = Instant.now();

        List<EventDocument> events = List.of(
                event("evt_ds", "ai_tech", "DeepSeek 发布新一代开源模型", "支持更低成本推理部署", List.of(), "passed", 92.0, now),
                event("evt_openai_only", "ai_tech", "OpenAI 更新多模态接口", "面向企业开发者开放", List.of(), "passed", 88.0, now),
                event("evt_metric", "business_industry", "Q4 芯片出货量创新高", "头部晶圆厂产能满载",
                        List.of(new EventDocument.KeyMetric("主要客户", "英伟达", "GPU 算力卡", "A1-S1")),
                        "passed", 80.0, now),
                event("evt_blocked_word", "ai_tech", "DeepSeek 与台.独违规词混写", "摘要", List.of(), "passed", 99.0, now),
                event("evt_pending", "ai_tech", "DeepSeek 未审核稿件", "摘要", List.of(), "pending", 95.0, now)
        );
        when(mongo.find(any(Query.class), eq(EventDocument.class))).thenReturn(events);

        RadarPreviewService service = new RadarPreviewService(mongo, null);
        RadarPreviewResponse preview = service.preview(new RadarPreviewRequest(
                "AI 追踪",
                "关注大模型与算力芯片",
                List.of("美国", "10月", "A", "开源模型", "AI"),
                List.of("DeepSeek", "英伟达"),
                List.of("ai_tech", "business_industry"),
                0.62,
                168,
                12
        ));

        // Ignored noise terms reported explicitly
        assertThat(preview.ignoredTerms()).extracting("term").containsExactlyInAnyOrder("美国", "10月", "A");
        assertThat(preview.ignoredTerms()).extracting("reason").containsExactlyInAnyOrder("stopword", "numeric_or_date", "too_short");
        assertThat(preview.effectiveTerms()).containsExactly("DeepSeek", "英伟达", "开源模型", "AI");

        // Blocked / pending excluded -> evaluated only 3 clean passed events
        assertThat(preview.evaluatedEventCount()).isEqualTo(3);
        // DeepSeek + 开源模型 hits evt_ds (top score); 英伟达 in key_metrics hits evt_metric (0.72);
        // OpenAI does NOT match ASCII boundary word "AI"!
        assertThat(preview.matchedCount()).isEqualTo(2);
        assertThat(preview.matches()).extracting("eventId").containsExactly("evt_ds", "evt_metric");
        assertThat(preview.matches().get(0).matchScore()).isGreaterThan(preview.matches().get(1).matchScore());
        assertThat(preview.matches().get(0).semanticScore()).isNull();
        assertThat(preview.matches().get(1).matchScore()).isEqualTo(0.72);
        assertThat(preview.matches().get(1).matchReason()).contains("英伟达");

        // Verify scoring parity helper
        assertThat(RadarTermAnalyzer.computeDegradedScore(1, 0)).isEqualTo(0.72);
        assertThat(RadarTermAnalyzer.computeDegradedScore(0, 1)).isEqualTo(0.64);
        assertThat(RadarTermAnalyzer.computeDegradedScore(1, 1)).isEqualTo(0.88);
        assertThat(RadarTermAnalyzer.computeDegradedScore(0, 2)).isEqualTo(0.82);
        assertThat(RadarTermAnalyzer.containsTerm("OpenAI 发布新品", "AI")).isFalse();
        assertThat(RadarTermAnalyzer.containsTerm("生成式 AI 突破", "AI")).isTrue();
    }

    @Test
    void radarServiceEnforcesEmptyRuleValidationChannelOwnershipAndDeleteOrphanCleanup() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        QuotaService quota = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        RadarSyncPublisher publisher = mock(RadarSyncPublisher.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        MongoTemplate mongo = mock(MongoTemplate.class);

        RadarService service = new RadarService(
                radarRepo, quota, limiter, publisher, new ObjectMapper(), null, channelRepo, mongo
        );

        // Empty rule rejected with RADAR_RULE_EMPTY
        assertThatThrownBy(() -> service.createRadar(
                user, new RadarUpsertRequest("空雷达", "   ", List.of(" "), List.of(), List.of(), 0.62, true)
        )).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.RADAR_RULE_EMPTY);

        // Unknown notification_channel_ids rejected
        when(channelRepo.findByUserIdAndEnabledTrueOrderByCreatedAtAsc("usr_1")).thenReturn(List.of(
                new NotificationChannelDocument("c1", "nch_email_1", "usr_1", "usr_1", "email", "邮箱",
                        "a***@b.com", "enc", true, false, Instant.now(), Instant.now(), "1.0")
        ));
        assertThatThrownBy(() -> service.createRadar(
                user, new RadarUpsertRequest(
                        "AI 雷达", "大模型", List.of(), List.of("DeepSeek"), List.of(), 0.62, true,
                        List.of("nch_other_user"), true, "08:30"
                )
        )).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Valid creation persists notification_channel_ids & sync_status = "pending"
        when(quota.getRadarLimit("beta_free")).thenReturn(10);
        when(radarRepo.save(any(RadarRuleDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        RadarResponse created = service.createRadar(
                user, new RadarUpsertRequest(
                        "AI 雷达", "大模型", List.of("算力"), List.of("DeepSeek"), List.of("ai_tech"), 0.62, true,
                        List.of("nch_email_1"), true, "08:30"
                )
        );
        assertThat(created.notificationChannelIds()).containsExactly("nch_email_1");
        assertThat(created.syncStatus()).isEqualTo("pending");
        assertThat(created.digestScheduleEnabled()).isTrue();
        assertThat(created.digestScheduleTime()).isEqualTo("08:30");

        // Update clearing all matching criteria -> RADAR_RULE_EMPTY
        RadarRuleDocument existing = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "AI 雷达", List.of("算力"), List.of("DeepSeek"),
                "大模型", List.of(), 100L, 0.62, true, null, null, null, null, true, "08:30", null,
                List.of("nch_email_1"), "synced", Instant.now(), Instant.now(), Instant.now(), "1.0"
        );
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(existing));
        assertThatThrownBy(() -> service.updateRadar(
                "usr_1", "rad_1",
                new RadarPatchRequest("AI 雷达", "", List.of(), List.of(), null, null, null)
        )).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.RADAR_RULE_EMPTY);

        // Delete removes orphan delivery_logs and radar_digests
        service.deleteRadar("usr_1", "rad_1");
        verify(radarRepo).delete(existing);
        verify(mongo).remove(any(Query.class), eq("delivery_logs"));
        verify(mongo).remove(any(Query.class), eq("radar_digests"));
    }

    @Test
    void perRadarChannelRoutingFiltersExternalChannelsInMatchAndDigestDelivery() {
        EventRepository eventRepo = mock(EventRepository.class);
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        MongoTemplate mongo = mock(MongoTemplate.class);
        QuotaService quota = mock(QuotaService.class);
        SecretBox secretBox = new SecretBox(PROPS);
        MailSender mailSender = mock(MailSender.class);
        WebhookClient webhookClient = mock(WebhookClient.class);

        when(mailSender.send(any())).thenReturn(new MailSender.MailSendResult(true, "ok"));
        when(eventRepo.findByEventIdAndSafetyStatus("evt_1", "passed"))
                .thenReturn(Optional.of(event("evt_1", "ai_tech", "DeepSeek 发布更新", "客观摘要", List.of(), "passed", 90.0, Instant.now())));
        when(userRepo.findByUserId("usr_1")).thenReturn(Optional.of(new UserDocument(
                "u1", "usr_1", "usr_1", "u@b.com", "用户", "hash", "user", "beta_free",
                List.of(), "tok", "active", Instant.now(), Instant.now(), "1.0"
        )));

        RadarRuleDocument scopedRadar = new RadarRuleDocument(
                "r1", "rad_1", "usr_1", "usr_1", "AI 雷达", List.of("算力"), List.of("DeepSeek"),
                "DeepSeek", List.of(), 10L, 0.62, true, "evt_1", null, null,
                new RadarRuleDocument.RadarDigestSnapshot("dig_1", "简报摘要", List.of(), List.of(), 1, List.of("evt_1"), Instant.now()),
                true, "08:00", null, List.of("nch_email_1"), "synced", Instant.now(), Instant.now(), Instant.now(), "1.0"
        );
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(scopedRadar));

        NotificationChannelDocument inApp = new NotificationChannelDocument(
                "c0", "nch_inapp", "usr_1", "usr_1", "in_app", "站内信", "in_app", "", true, true, Instant.now(), Instant.now(), "1.0"
        );
        NotificationChannelDocument email1 = new NotificationChannelDocument(
                "c1", "nch_email_1", "usr_1", "usr_1", "email", "主邮箱", "a***@b.com",
                secretBox.encrypt("alice@example.com"), true, false, Instant.now(), Instant.now(), "1.0",
                "realtime", "daily", "08:30", null, null, false, "22:00", "08:00"
        );
        NotificationChannelDocument feishu2 = new NotificationChannelDocument(
                "c2", "nch_feishu_2", "usr_1", "usr_1", "feishu", "未选中飞书", "https://open.feishu.cn/.../****",
                secretBox.encrypt("https://open.feishu.cn/open-apis/bot/v2/hook/abc"), true, false, Instant.now(), Instant.now(), "1.0"
        );
        when(channelRepo.findByUserIdAndEnabledTrueOrderByCreatedAtAsc("usr_1")).thenReturn(List.of(inApp, email1, feishu2));
        when(deliveryRepo.save(any(DeliveryLogDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        // 1. Match delivery routes to in_app + nch_email_1 ONLY (not nch_feishu_2)
        RadarMatchDeliveryService matchService = new RadarMatchDeliveryService(
                new ObjectMapper(), eventRepo, radarRepo, userRepo, channelRepo, deliveryRepo,
                mongo, quota, secretBox, webhookClient, mailSender, PROPS
        );
        matchService.processMatchEnvelope(new StreamEnvelope(
                "m1", "radar.match", StreamEnvelope.SCHEMA_VERSION, Instant.now(), "tr_1", "worker-py",
                "{\"user_id\":\"usr_1\",\"radar_id\":\"rad_1\",\"event_id\":\"evt_1\",\"match_score\":0.88,\"matched_terms\":[\"DeepSeek\"]}"
        ));
        ArgumentCaptor<DeliveryLogDocument> savedLogs = ArgumentCaptor.forClass(DeliveryLogDocument.class);
        verify(deliveryRepo, org.mockito.Mockito.times(2)).save(savedLogs.capture());
        assertThat(savedLogs.getAllValues()).extracting(DeliveryLogDocument::channelConfigId)
                .containsExactlyInAnyOrder("nch_inapp", "nch_email_1");
        verify(mailSender).send(any());
        verify(webhookClient, never()).sendText(any());

        // 2. Digest delivery routes to nch_email_1 ONLY (not nch_feishu_2)
        when(mongo.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(new Document("event_id", "evt_1")));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(event("evt_1", "ai_tech", "DeepSeek 发布更新", "客观摘要", List.of(), "passed", 90.0, Instant.now())));

        ExternalNotificationDispatcher dispatcher = mock(ExternalNotificationDispatcher.class);
        when(dispatcher.dispatch(any(), any(), any(), any(), any()))
                .thenReturn(new ExternalNotificationDispatcher.DispatchResult(true, null));

        RadarDigestService digestService = new RadarDigestService(
                radarRepo, deliveryRepo, eventRepo, channelRepo, userRepo, mongo, quota,
                mock(SlidingWindowRateLimiter.class), mock(AiRpcClient.class), dispatcher, PROPS
        );
        digestService.deliverDigestToChannels(scopedRadar, false);

        ArgumentCaptor<NotificationChannelDocument> dispatchedChannel = ArgumentCaptor.forClass(NotificationChannelDocument.class);
        verify(dispatcher).dispatch(dispatchedChannel.capture(), any(), any(), any(), any());
        assertThat(dispatchedChannel.getValue().channelConfigId()).isEqualTo("nch_email_1");
    }

    @Test
    void radarDigestPrioritizesHigherMatchScoreHandlesMissingScoreAndStaysFailClosed() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        MongoTemplate mongo = mock(MongoTemplate.class);
        RadarDigestService digestService = new RadarDigestService(
                radarRepo, deliveryRepo, eventRepo,
                mock(NotificationChannelRepository.class), mock(UserRepository.class),
                mongo, mock(QuotaService.class), mock(SlidingWindowRateLimiter.class),
                mock(AiRpcClient.class), mock(ExternalNotificationDispatcher.class), PROPS
        );

        RadarRuleDocument radar = new RadarRuleDocument(
                "id1", "rad_rank", "usr_1", "usr_1", "AI算力雷达",
                List.of("算力"), List.of(), "AI算力", List.of(), null,
                0.62, true, "evt_origin", null, Instant.now(), null,
                Instant.now(), Instant.now(), "1.0"
        );

        // Newer low-score event appears first; duplicate evt_high has lower older score then higher score;
        // evt_missing_score has no match_score (-> 0.0 + recency tie-breaker); evt_blocked/evt_hard must be dropped.
        when(mongo.find(any(Query.class), eq(Document.class), eq("delivery_logs"))).thenReturn(List.of(
                new Document("event_id", "evt_new_low").append("match_score", 0.55),
                new Document("event_id", "evt_missing_1"),
                new Document("event_id", "evt_high").append("match_score", 0.92),
                new Document("event_id", "evt_high").append("match_score", 0.60),
                new Document("event_id", "evt_blocked").append("match_score", 0.99),
                new Document("event_id", "evt_hard").append("match_score", 0.98),
                new Document("event_id", "evt_missing_2").append("match_score", "bad")
        ));
        Instant now = Instant.now();
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(List.of(
                event("evt_new_low", "ai_tech", "算力常规进展", "摘要", List.of(), "passed", 70.0, now),
                event("evt_missing_1", "ai_tech", "算力补充动态1", "摘要", List.of(), "passed", 65.0, now),
                event("evt_high", "ai_tech", "国产GPU万卡突破", "摘要", List.of(), "passed", 95.0, now),
                event("evt_hard", "ai_tech", "包含台.独违规词", "摘要", List.of(), "passed", 99.0, now),
                event("evt_missing_2", "ai_tech", "算力补充动态2", "摘要", List.of(), "passed", 60.0, now),
                event("evt_origin", "ai_tech", "来源事件", "摘要", List.of(), "passed", 55.0, now)
        ));

        List<String> ranked = digestService.resolvePassedRadarEventIds("usr_1", radar, 10);
        assertThat(ranked).containsExactly("evt_high", "evt_new_low", "evt_missing_1", "evt_missing_2", "evt_origin");

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongo).find(queryCaptor.capture(), eq(Document.class), eq("delivery_logs"));
        assertThat(queryCaptor.getValue().getFieldsObject().get("match_score")).isEqualTo(1);
    }

    @Test
    void supportsNchPrefixExtractionShanghaiActivityBucketingAndBlockedCountExclusion() throws Exception {
        // 1. nch_ prefix extraction fix (via package-private method reflection)
        Method extract = NotificationInboxService.class.getDeclaredMethod(
                "extractChannelConfigIdFromIdempotencyKey", String.class, String.class
        );
        extract.setAccessible(true);
        assertThat(extract.invoke(null, "rm:u:r:e:email:nch_abc123", "email")).isEqualTo("nch_abc123");
        assertThat(extract.invoke(null, "rm:u:r:e:email:chn_legacy", "email")).isEqualTo("chn_legacy");
        assertThat(extract.invoke(null, "rm:u:r:e:webhook:nch_hook9", null)).isEqualTo("nch_hook9");

        // 2. listRadars & getWorkspace exclude blocked/missing events and bucket activity_7d in Asia/Shanghai
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        MongoTemplate mongo = mock(MongoTemplate.class);
        RadarWorkspaceService wsService = new RadarWorkspaceService(
                radarRepo, mock(DeliveryLogRepository.class), eventRepo,
                mock(NotificationChannelRepository.class), mock(UserRepository.class),
                mongo, mock(QuotaService.class), mock(SlidingWindowRateLimiter.class),
                mock(RadarSyncPublisher.class), mock(AiRpcClient.class),
                new SecretBox(PROPS), mock(MailSender.class), mock(WebhookClient.class), PROPS, new ObjectMapper()
        );

        ZoneId shanghai = ZoneId.of("Asia/Shanghai");
        // 20:00 UTC yesterday = 04:00 Asia/Shanghai today
        LocalDate shanghaiToday = LocalDate.now(shanghai);
        Instant earlyMorningShanghai = ZonedDateTime.of(shanghaiToday, java.time.LocalTime.of(4, 0), shanghai).toInstant();

        RadarRuleDocument radar = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "雷达", List.of("核电"), List.of(),
                "核电", List.of(), null, 0.62, true, "evt_ok", null, earlyMorningShanghai, null,
                earlyMorningShanghai, earlyMorningShanghai, "1.0"
        );
        when(radarRepo.findByUserIdOrderByCreatedAtDesc("usr_1")).thenReturn(List.of(radar));
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(radar));

        when(mongo.find(any(Query.class), eq(Document.class), eq("delivery_logs"))).thenReturn(List.of(
                new Document("radar_id", "rad_1").append("event_id", "evt_ok").append("created_at", Date.from(earlyMorningShanghai)).append("read_at", null),
                new Document("radar_id", "rad_1").append("event_id", "evt_ok").append("created_at", Date.from(earlyMorningShanghai)).append("read_at", null), // duplicate event_id
                new Document("radar_id", "rad_1").append("event_id", "evt_blocked").append("created_at", Date.from(earlyMorningShanghai)).append("read_at", null),
                new Document("radar_id", "rad_1").append("event_id", "evt_hard").append("created_at", Date.from(earlyMorningShanghai)).append("read_at", null)
        ));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(List.of(
                event("evt_ok", "business_industry", "国产核电新机组开工", "摘要", List.of(), "passed", 85.0, earlyMorningShanghai),
                event("evt_hard", "business_industry", "包含台.独违规词", "摘要", List.of(), "passed", 80.0, earlyMorningShanghai)
        ));

        // listRadars counts ONLY deduplicated passed non-blocked event_id
        List<RadarResponse> radars = wsService.listRadars("usr_1");
        assertThat(radars.get(0).totalMatchedCount()).isEqualTo(1);
        assertThat(radars.get(0).unreadCount()).isEqualTo(1);

        // getWorkspace activity_7d buckets 04:00 Asia/Shanghai into Shanghai's today (not UTC yesterday)
        when(mongo.find(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(List.of(
                new DeliveryLogDocument("d1", "dlv_1", "k1", "usr_1", "rad_1", "雷达", "evt_ok",
                        "国产核电新机组开工", "摘要", "business_industry", "in_app", null, 0.9, List.of("核电"),
                        "sent", null, 1, null, earlyMorningShanghai, earlyMorningShanghai, "1.0")
        ));
        RadarWorkspaceResponse ws = wsService.getWorkspace(user, "rad_1", 20);
        assertThat(ws.totalMatchedCount()).isEqualTo(1);
        assertThat(ws.unreadCount()).isEqualTo(1);
        assertThat(ws.activity7d())
                .filteredOn(p -> p.date().equals(shanghaiToday.toString()))
                .singleElement()
                .extracting("count")
                .isEqualTo(1);
    }

    @Test
    void previewAppliesExcludeKeywordsAndSourceAllowDenyWithMultiSourceProtection() {
        MongoTemplate mongo = mock(MongoTemplate.class);
        Instant now = Instant.now();

        EventDocument keptClean = new EventDocument(
                null, "evt_keep", "evt_keep", "ai_tech", "DeepSeek 开源新推理引擎", "降低推理成本", null,
                List.of(), List.of(new EventDocument.SourceMosaic("src_reuters", "路透社", "报道", "A1-S1")),
                List.of(), List.of(), List.of("路透社"), 1, 1, "passed", true, 90.0, now, now, "1.0"
        );
        EventDocument excludedByKeyword = new EventDocument(
                null, "evt_ex_kw", "evt_ex_kw", "ai_tech", "DeepSeek 概念股涨停广告", "营销软文", null,
                List.of(), List.of(new EventDocument.SourceMosaic("src_reuters", "路透社", "报道", "A1-S1")),
                List.of(), List.of(), List.of("路透社"), 1, 1, "passed", true, 88.0, now, now, "1.0"
        );
        EventDocument onlyBlockedSource = new EventDocument(
                null, "evt_blk_src", "evt_blk_src", "ai_tech", "DeepSeek 模型基准测试", "单一黑名单来源", null,
                List.of(), List.of(new EventDocument.SourceMosaic("src_spam", "八卦快讯", "传闻", "A1-S1")),
                List.of(), List.of(), List.of("八卦快讯"), 1, 1, "passed", true, 86.0, now, now, "1.0"
        );
        EventDocument multiSourceKept = new EventDocument(
                null, "evt_multi", "evt_multi", "ai_tech", "DeepSeek 企业部署进展", "多源报道含黑名单与白名单", null,
                List.of(), List.of(
                        new EventDocument.SourceMosaic("src_spam", "八卦快讯", "快讯", "A1-S1"),
                        new EventDocument.SourceMosaic("src_xinhua", "新华社", "通稿", "A2-S1")
                ),
                List.of(), List.of(), List.of("八卦快讯", "新华社"), 2, 2, "passed", true, 85.0, now, now, "1.0"
        );
        when(mongo.find(any(Query.class), eq(EventDocument.class)))
                .thenReturn(List.of(keptClean, excludedByKeyword, onlyBlockedSource, multiSourceKept));

        RadarPreviewService service = new RadarPreviewService(mongo, null);

        // Exclude keyword + exclude source (multi-source event MUST survive!)
        RadarPreviewResponse resp1 = service.preview(new RadarPreviewRequest(
                "AI 降噪", "大模型", List.of(), List.of("DeepSeek"), List.of("ai_tech"), 0.62, 168, 12,
                List.of("广告"), List.of(), List.of("src_spam")
        ));
        assertThat(resp1.matches()).extracting("eventId").containsExactly("evt_keep", "evt_multi");

        // Include source allowlist by source_id
        RadarPreviewResponse resp2 = service.preview(new RadarPreviewRequest(
                "AI 白名单", "大模型", List.of(), List.of("DeepSeek"), List.of("ai_tech"), 0.62, 168, 12,
                List.of(), List.of("src_xinhua"), List.of()
        ));
        assertThat(resp2.matches()).extracting("eventId").containsExactly("evt_multi");

        // Sensitive word inside exclude_keywords is rejected
        assertThatThrownBy(() -> service.preview(new RadarPreviewRequest(
                "违规", "大模型", List.of(), List.of("DeepSeek"), List.of(), 0.62, 168, 12,
                List.of("台.独"), List.of(), List.of()
        ))).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);
    }

    private static EventDocument event(
            String id,
            String channelKey,
            String title,
            String summary,
            List<EventDocument.KeyMetric> metrics,
            String safetyStatus,
            double heatScore,
            Instant updatedAt
    ) {
        return new EventDocument(
                null, id, id, channelKey, title, summary, null,
                metrics, List.of(), List.of(), List.of(), List.of("新华社"),
                1, 1, safetyStatus, true, heatScore, updatedAt, updatedAt, "1.0"
        );
    }
}
