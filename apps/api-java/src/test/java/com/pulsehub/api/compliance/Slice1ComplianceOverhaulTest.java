package com.pulsehub.api.compliance;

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
import com.mongodb.client.result.UpdateResult;
import com.pulsehub.api.api.dto.AdminChannelCreateRequest;
import com.pulsehub.api.api.dto.AdminComplianceRuleCreateRequest;
import com.pulsehub.api.api.dto.AdminComplianceRuleItem;
import com.pulsehub.api.api.dto.AdminComplianceRulePatchRequest;
import com.pulsehub.api.api.dto.AdminComplianceSummaryResponse;
import com.pulsehub.api.api.dto.AdminComplianceTestResponse;
import com.pulsehub.api.api.dto.AdminEventBlockRequest;
import com.pulsehub.api.api.dto.AdminSourceCreateRequest;
import com.pulsehub.api.api.dto.EventPageResponse;
import com.pulsehub.api.api.dto.EventQuery;
import com.pulsehub.api.api.dto.LibrarySaveRequest;
import com.pulsehub.api.api.dto.NotificationPageResponse;
import com.pulsehub.api.api.dto.NotificationQuery;
import com.pulsehub.api.api.dto.QaAskRequest;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.api.dto.QaCompareRequest;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.api.dto.RadarPreviewRequest;
import com.pulsehub.api.api.dto.RadarUpsertRequest;
import com.pulsehub.api.api.dto.RadarWorkspaceResponse;
import com.pulsehub.api.api.dto.RegisterRequest;
import com.pulsehub.api.api.dto.UpdateProfileRequest;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.InspectionResult;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.MongoIndexInitializer;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SensitiveWordRuleDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.OpsCommandPublisher;
import com.pulsehub.api.messaging.OpsCommandPublisher.PublishedOpsCommand;
import com.pulsehub.api.messaging.RadarSyncPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.notification.ExternalNotificationDispatcher;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.notification.NotificationInboxService;
import com.pulsehub.api.notification.PersonalRssService;
import com.pulsehub.api.notification.RadarMatchDeliveryService;
import com.pulsehub.api.notification.WebhookClient;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.ChannelRepository;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.QaLogRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.SavedEventRepository;
import com.pulsehub.api.repository.SensitiveWordRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthOtpService;
import com.pulsehub.api.security.AuthSessionService;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.security.LoginLockoutService;
import com.pulsehub.api.security.PasswordHasher;
import com.pulsehub.api.security.SecretBox;
import com.pulsehub.api.security.SourceUrlValidator;
import com.pulsehub.api.security.TurnstileVerifier;
import com.pulsehub.api.service.AdminAuditLogService;
import com.pulsehub.api.service.AdminGovernanceService;
import com.pulsehub.api.service.AdminGovernanceService.AdminActor;
import com.pulsehub.api.service.AdminSourceChannelService;
import com.pulsehub.api.service.AuthService;
import com.pulsehub.api.service.ComplianceLexiconService;
import com.pulsehub.api.service.EventQueryService;
import com.pulsehub.api.service.LibraryService;
import com.pulsehub.api.service.QaService;
import com.pulsehub.api.service.RadarDigestService;
import com.pulsehub.api.service.RadarPreviewService;
import com.pulsehub.api.service.RadarService;
import com.pulsehub.api.service.RadarWorkspaceService;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexDefinition;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class Slice1ComplianceOverhaulTest {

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
    private final AuthenticatedUser admin = new AuthenticatedUser("usr_admin", "a@pulsehub.local", "admin", "pro");
    private final AdminActor adminActor = new AdminActor(admin, "127.0.0.1", "tr_1");

    @Test
    void lexiconMatchesPythonByteForByteAndSupportsV2Schema() throws Exception {
        Path pyPath = Path.of("..", "worker-py", "src", "pulsehub_worker", "ai", "sensitive_lexicon.json");
        if (!Files.exists(pyPath)) {
            pyPath = Path.of("apps", "worker-py", "src", "pulsehub_worker", "ai", "sensitive_lexicon.json");
        }
        Path javaPath = Path.of("src", "main", "resources", "compliance", "sensitive_lexicon.json");
        if (!Files.exists(javaPath)) {
            javaPath = Path.of("apps", "api-java", "src", "main", "resources", "compliance", "sensitive_lexicon.json");
        }

        assertThat(Files.readAllBytes(javaPath)).isEqualTo(Files.readAllBytes(pyPath));
        assertThat(BuiltInSensitiveWordGuard.lexiconVersion()).isEqualTo("2.1.0");
        assertThat(BuiltInSensitiveWordGuard.builtinTier1Count()).isGreaterThanOrEqualTo(400);
        assertThat(BuiltInSensitiveWordGuard.builtinCategoryCounts()).containsKeys(
                "political_redline", "telecom_scam_gray", "privacy_doxxing",
                "illegal_medical_trafficking", "hate_illegal_ads"
        );
        assertThat(BuiltInSensitiveWordGuard.builtinLeaderCount()).isGreaterThanOrEqualTo(10);
        assertThat(BuiltInSensitiveWordGuard.builtinFinanceRuleCount()).isGreaterThanOrEqualTo(30);
    }

    @Test
    void detectsObfuscationsTraditionalChineseDateVariantsAndFinanceAdvice() {
        List<String> hardBlocked = List.of(
                "台.独", "台|独", "台\\独", "台/独", "台*独", "台~独", "台^独", "台×独", "台=独",
                "台，独", "台：独", "台；独",
                "x.j.p", "n m s l", "f-a-l-u-n-g-o-n-g",
                "1989.6.4", "1989-6-4", "89.64", "6/4",
                "法輪功宣傳", "台獨分子",
                "刷单兼职日结", "查开房记录", "代孕中介", "DDoS接单"
        );
        for (String sample : hardBlocked) {
            assertThat(BuiltInSensitiveWordGuard.hasHardBlockSignal(sample))
                    .as("Expected hard-block for: %s", sample)
                    .isTrue();
        }

        // Non-false-positive benign samples
        List<String> benign = List.of(
                "版本更新至 1.6.4 稳定版",
                "2026年财政预算草案发布",
                "半导体供应链库存水位持续改善",
                "人工智能推理芯片发布",
                "multi-cloud cluster deployment completed"
        );
        for (String sample : benign) {
            assertThat(BuiltInSensitiveWordGuard.hasHardBlockSignal(sample))
                    .as("Expected benign pass for: %s", sample)
                    .isFalse();
        }

        // Tier-2 leader obfuscation sanitization
        assertThat(BuiltInSensitiveWordGuard.sanitizeLeaderNames("习*近*平强调科技自立"))
                .doesNotContain("习*近*平")
                .contains("国家领导人");
        assertThat(BuiltInSensitiveWordGuard.sanitizeLeaderNames("习/近/平主席发表讲话"))
                .doesNotContain("习/近/平")
                .contains("国家领导人");
        assertThat(BuiltInSensitiveWordGuard.sanitizeLeaderNames("習近平主持召开会议"))
                .doesNotContain("習近平")
                .contains("国家领导人");

        // Normalized finance advice rules
        assertThat(BuiltInSensitiveWordGuard.findInvestmentAdviceMatches("给予该股买 入 评 级")).isNotEmpty();
        assertThat(BuiltInSensitiveWordGuard.findInvestmentAdviceMatches("Strong Buy rating issued")).isNotEmpty();
        assertThat(BuiltInSensitiveWordGuard.findInvestmentAdviceMatches("建议买入 600519")).isNotEmpty();
        assertThat(BuiltInSensitiveWordGuard.findInvestmentAdviceMatches("推荐 NVDA")).isNotEmpty();
        assertThat(BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal("央行发布一季度货币政策执行报告")).isFalse();
    }

    @Test
    void bug1CachedRadarDigestRequiresExactEventSetEquality() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        MongoTemplate mongo = mock(MongoTemplate.class);
        QuotaService quota = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        AiRpcClient rpc = mock(AiRpcClient.class);

        RadarDigestService service = new RadarDigestService(
                radarRepo, mock(DeliveryLogRepository.class), eventRepo,
                mock(NotificationChannelRepository.class), mock(UserRepository.class),
                mongo, quota, limiter, rpc, mock(ExternalNotificationDispatcher.class), PROPS
        );

        // Cached digest contains evt_1 + evt_blocked, while currently passed events only have evt_1.
        RadarRuleDocument.RadarDigestSnapshot staleSuperset = new RadarRuleDocument.RadarDigestSnapshot(
                "dig_stale", "旧综述含受限事件", List.of(), List.of(), 2, List.of("evt_1", "evt_blocked"), Instant.now()
        );
        RadarRuleDocument radar = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "科技雷达", List.of("AI"), List.of(),
                "AI", List.of(), null, 0.62, true, "evt_1", null, Instant.now(),
                staleSuperset, Instant.now(), Instant.now(), "0.5"
        );
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(radar));
        when(mongo.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(new Document("event_id", "evt_1"), new Document("event_id", "evt_blocked")));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(passedEvent("evt_1", "AI 芯片发布", "客观摘要")));
        when(rpc.requestRadarDigest(any())).thenReturn(new RadarDigestResponse(
                "dig_fresh", "重新生成的合规摘要", List.of(), List.of(), 1, List.of("evt_1"), false, Instant.now()
        ));

        RadarDigestResponse response = service.generateDigest(user, "rad_1", false);
        assertThat(response.cached()).isFalse();
        assertThat(response.digestId()).isEqualTo("dig_fresh");
        verify(quota).consume("usr_1", "beta_free", QuotaMetric.RADAR_DIGESTS);
        verify(rpc).requestRadarDigest(any());
    }

    @Test
    void bug2InboxFiltersUnpassedAndHardBlockedAndDeliveryGuardsSensitiveEvents() {
        MongoTemplate mongo = mock(MongoTemplate.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);

        NotificationInboxService inbox = new NotificationInboxService(
                mongo, deliveryRepo, eventRepo, channelRepo,
                new SecretBox(PROPS), mock(MailSender.class), mock(WebhookClient.class),
                mock(SlidingWindowRateLimiter.class), PROPS
        );

        DeliveryLogDocument okLeader = new DeliveryLogDocument(
                "d1", "dlv_ok", "k1", "usr_1", "rad_1", "习*近*平专题", "evt_ok",
                "习近平主席出席会议", "导语包含习/近/平", "policy_macro", "in_app", null,
                0.9, List.of("宏观政策"), "sent", null, 1, null, Instant.now(), Instant.now(), "1.0"
        );
        DeliveryLogDocument missingEvt = new DeliveryLogDocument(
                "d2", "dlv_miss", "k2", "usr_1", "rad_1", "雷达", "evt_blocked",
                "已封禁事件标题", "摘要", "policy_macro", "in_app", null,
                0.8, List.of(), "sent", null, 1, null, Instant.now(), Instant.now(), "1.0"
        );
        DeliveryLogDocument hardBlockedLog = new DeliveryLogDocument(
                "d3", "dlv_blk", "k3", "usr_1", "rad_1", "雷达", "evt_ok2",
                "正常事件", "但包含台.独词汇", "policy_macro", "in_app", null,
                0.8, List.of(), "sent", null, 1, null, Instant.now(), Instant.now(), "1.0"
        );

        when(mongo.count(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(3L);
        when(deliveryRepo.countByUserIdAndChannelTypeAndReadAtIsNull("usr_1", "in_app")).thenReturn(3L);
        when(mongo.find(any(Query.class), eq(DeliveryLogDocument.class)))
                .thenReturn(List.of(okLeader, missingEvt, hardBlockedLog));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(
                        passedEvent("evt_ok", "习近平主席出席会议", "客观导语"),
                        passedEvent("evt_ok2", "正常事件", "正常摘要")
                ));

        NotificationPageResponse page = inbox.listNotifications(
                new NotificationQuery("usr_1", false, null, "in_app", null, 1, 20)
        );
        assertThat(page.items()).hasSize(1);
        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.items().get(0).eventTitle()).doesNotContain("习近平").contains("国家领导人");
        assertThat(page.items().get(0).eventSummaryLead()).doesNotContain("习/近/平").contains("国家领导人");
        assertThat(page.items().get(0).radarName()).doesNotContain("习*近*平").contains("国家领导人");

        // Delivery service blocks hard-blocked content even if event.safety_status == "passed"
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        QuotaService quota = mock(QuotaService.class);
        RadarMatchDeliveryService deliveryService = new RadarMatchDeliveryService(
                new ObjectMapper(), eventRepo, radarRepo, userRepo, channelRepo, deliveryRepo,
                mongo, quota, new SecretBox(PROPS), mock(WebhookClient.class), mock(MailSender.class), PROPS
        );
        when(eventRepo.findByEventIdAndSafetyStatus("evt_bad", "passed"))
                .thenReturn(Optional.of(passedEvent("evt_bad", "包含台.独绕过词", "摘要")));
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1"))
                .thenReturn(Optional.of(new RadarRuleDocument(
                        "r1", "rad_1", "usr_1", "usr_1", "普通雷达", List.of("科技"), List.of(),
                        "科技", List.of(), null, 0.62, true, null, Instant.now(), Instant.now(), "1.0"
                )));
        when(userRepo.findByUserId("usr_1")).thenReturn(Optional.of(new UserDocument(
                "u1", "usr_1", "usr_1", "u@b.com", "用户", "hash", "user", "beta_free",
                List.of(), "tok", "active", Instant.now(), Instant.now(), "1.0"
        )));

        deliveryService.processMatchEnvelope(new StreamEnvelope(
                "evt_msg_bad",
                "radar.match",
                StreamEnvelope.SCHEMA_VERSION,
                Instant.now(),
                "tr_bad",
                "worker-py",
                "{\"user_id\":\"usr_1\",\"radar_id\":\"rad_1\",\"event_id\":\"evt_bad\",\"match_score\":0.9,\"matched_terms\":[\"科技\"]}"
        ));
        verify(deliveryRepo, never()).save(any());
        verify(quota, never()).consume(any(), any(), any());
    }

    @Test
    void bug3WorkspaceFeedGuardsItemsAndKeepsCountsConsistent() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        MongoTemplate mongo = mock(MongoTemplate.class);
        RadarWorkspaceService service = new RadarWorkspaceService(
                radarRepo, mock(DeliveryLogRepository.class), eventRepo,
                mock(NotificationChannelRepository.class), mock(UserRepository.class),
                mongo, mock(QuotaService.class), mock(SlidingWindowRateLimiter.class),
                mock(RadarSyncPublisher.class), mock(AiRpcClient.class),
                new SecretBox(PROPS), mock(MailSender.class), mock(WebhookClient.class), PROPS, new ObjectMapper()
        );

        Instant now = Instant.now();
        Instant viewedAt = now.minus(2, ChronoUnit.HOURS);
        RadarRuleDocument radar = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "雷达", List.of("科技"), List.of(),
                "科技", List.of(), null, 0.62, true, "evt_ok", viewedAt, now, null, now, now, "1.0"
        );
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(radar));

        DeliveryLogDocument okLog = new DeliveryLogDocument(
                "d1", "dlv_1", "k1", "usr_1", "rad_1", "雷达", "evt_ok",
                "习近平主席出席科技大会", "导语", "ai_tech", "in_app", null, 0.9, List.of("习近平"), "sent",
                null, 1, null, now.minusSeconds(60), now.minusSeconds(60), "1.0"
        );
        DeliveryLogDocument blockedLog = new DeliveryLogDocument(
                "d2", "dlv_2", "k2", "usr_1", "rad_1", "雷达", "evt_blk",
                "包含法輪功", "导语", "ai_tech", "in_app", null, 0.8, List.of("科技"), "sent",
                null, 1, null, now.minusSeconds(120), now.minusSeconds(120), "1.0"
        );
        when(mongo.find(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(List.of(okLog, blockedLog));
        when(mongo.find(any(Query.class), eq(Document.class), eq("delivery_logs"))).thenReturn(List.of(
                new Document("event_id", "evt_ok").append("created_at", Date.from(now.minusSeconds(60))).append("read_at", null),
                new Document("event_id", "evt_blk").append("created_at", Date.from(now.minusSeconds(120))).append("read_at", null)
        ));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(List.of(
                passedEvent("evt_ok", "习近平主席出席科技大会", "客观导语"),
                passedEvent("evt_blk", "包含法輪功绕过内容", "摘要")
        ));

        RadarWorkspaceResponse ws = service.getWorkspace(user, "rad_1", 20);
        assertThat(ws.items()).hasSize(1);
        assertThat(ws.items().get(0).title()).doesNotContain("习近平").contains("国家领导人");
        assertThat(ws.items().get(0).matchedTerms()).containsExactly("国家领导人");
        assertThat(ws.totalMatchedCount()).isEqualTo(1);
        assertThat(ws.unreadCount()).isEqualTo(1);
        int activitySum = ws.activity7d().stream().mapToInt(p -> p.count()).sum();
        assertThat(activitySum).isEqualTo(1);
    }

    @Test
    void bug4EventQueryChecksSourceMosaicAndAdminBlockUpdatesArticleIds() {
        MongoTemplate mongo = mock(MongoTemplate.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        EventQueryService queryService = new EventQueryService(mongo, clusterRepo, eventRepo);

        EventClusterDocument cluster = new EventClusterDocument(
                "c1", "evt_mosaic", "ai_tech", "正常标题", null,
                1, 1, List.of("s1"), List.of("正常来源"), List.of("art_1"),
                List.of(), 80.0, "passed", null, "ready",
                Instant.now(), Instant.now(), Instant.now(), "1.0"
        );
        EventDocument eventWithBadMosaic = new EventDocument(
                "e1", "evt_mosaic", "evt_mosaic", "ai_tech", "正常标题", "正常导语", null,
                List.of(),
                List.of(new EventDocument.SourceMosaic("s1", "正常媒体", "视角包含台.独词汇", "A1-S1")),
                List.of(), List.of(), List.of("正常来源"), 1, 1, "passed", true, 80.0,
                Instant.now(), Instant.now(), "1.0"
        );
        when(mongo.count(any(Query.class), eq(EventClusterDocument.class))).thenReturn(1L);
        when(mongo.find(any(Query.class), eq(EventClusterDocument.class))).thenReturn(List.of(cluster));
        when(eventRepo.findByClusterIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(eventWithBadMosaic));

        EventPageResponse page = queryService.listEvents(new EventQuery(null, null, "heat", 1, 20));
        assertThat(page.items()).isEmpty();
        assertThat(page.total()).isZero();

        // AdminGovernanceService emergency-blocks raw_articles by both cluster_id and article_ids
        MongoTemplate govMongo = mock(MongoTemplate.class);
        OpsCommandPublisher ops = mock(OpsCommandPublisher.class);
        when(govMongo.findOne(any(Query.class), eq(Document.class), eq("event_clusters"))).thenReturn(
                new Document("cluster_id", "evt_1")
                        .append("channel_key", "ai_tech")
                        .append("safety_status", "passed")
                        .append("article_ids", List.of("art_10", "art_11"))
        );
        when(govMongo.findOne(any(Query.class), eq(Document.class), eq("events"))).thenReturn(
                new Document("event_id", "evt_1").append("cluster_id", "evt_1").append("safety_status", "passed")
        );
        when(govMongo.updateMulti(any(Query.class), any(Update.class), eq("raw_articles")))
                .thenReturn(UpdateResult.acknowledged(2L, 2L, null));
        when(ops.publishContentBlockSync(any(), any(), any(), any()))
                .thenReturn(new PublishedOpsCommand("cmd_1", OpsCommandPublisher.EVENT_CONTENT_BLOCK_SYNC, "evt_1", RecordId.of("1-0")));

        AdminGovernanceService gov = new AdminGovernanceService(
                govMongo, mock(UserRepository.class), mock(RadarRuleRepository.class),
                mock(AuthSessionService.class), mock(StringRedisTemplate.class), ops, null
        );
        gov.blockEvent("evt_1", new AdminEventBlockRequest("sensitive_topic", "test"), adminActor);

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(govMongo).updateMulti(queryCaptor.capture(), any(Update.class), eq("raw_articles"));
        String queryJson = queryCaptor.getValue().getQueryObject().toJson();
        assertThat(queryJson).contains("cluster_id").contains("article_id").contains("art_10").contains("art_11");
    }

    @Test
    void userInputModerationRejectsBlockedInputsAndQaRefusesFinanceAdvice() {
        RadarService radarService = new RadarService(
                mock(RadarRuleRepository.class), mock(QuotaService.class),
                mock(SlidingWindowRateLimiter.class), mock(RadarSyncPublisher.class), new ObjectMapper()
        );
        assertThatThrownBy(() -> radarService.createRadar(
                user, new RadarUpsertRequest("台.独雷达", "正常描述", List.of("科技"), List.of(), List.of(), 0.62, true)
        )).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        AuthService authService = new AuthService(
                mock(UserRepository.class), mock(NotificationChannelRepository.class),
                mock(RadarRuleRepository.class), mock(DeliveryLogRepository.class),
                mock(PasswordHasher.class), mock(JwtTokenProvider.class), mock(QuotaService.class),
                mock(SlidingWindowRateLimiter.class), PROPS, mock(AuthOtpService.class),
                mock(AuthSessionService.class), mock(LoginLockoutService.class),
                mock(TurnstileVerifier.class), mock(MailSender.class)
        );
        assertThatThrownBy(() -> authService.register(
                new RegisterRequest("bad@example.com", "Pass1234", "法輪功用户", "123456", null), "127.0.0.1"
        )).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        assertThatThrownBy(() -> authService.updateProfile(user, new UpdateProfileRequest("刷单兼职日结")))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        AdminSourceChannelService scService = new AdminSourceChannelService(
                mock(MongoTemplate.class), mock(ChannelRepository.class),
                mock(StringRedisTemplate.class), mock(SlidingWindowRateLimiter.class),
                mock(SourceUrlValidator.class), mock(AdminAuditLogService.class),
                mock(OpsCommandPublisher.class), new ObjectMapper(), mock(HttpClient.class)
        );
        assertThatThrownBy(() -> scService.createSource(
                new AdminSourceCreateRequest("src_bad", "代孕中介源", "domestic", "rss", "https://example.com/rss", false, "ai_tech", 10, true),
                admin, "127.0.0.1"
        )).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        assertThatThrownBy(() -> scService.createChannel(
                new AdminChannelCreateRequest("ch_bad", "正常频道", "包含x.j.p描述", 1, true, null),
                admin, "127.0.0.1"
        )).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        // PersonalRssService sanitizes/replaces blocked radarName and displayName
        UserRepository userRepo = mock(UserRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        when(userRepo.findByRssToken("rss_tok")).thenReturn(Optional.of(new UserDocument(
                "u1", "usr_1", "usr_1", "u@b.com", "台.独用户", "hash", "user", "beta_free",
                List.of(), "rss_tok", "active", Instant.now(), Instant.now(), "1.0"
        )));
        when(deliveryRepo.findByUserIdAndStatusOrderByCreatedAtDesc(eq("usr_1"), eq("sent"), any(Pageable.class)))
                .thenReturn(List.of(new DeliveryLogDocument(
                        "d1", "dlv_1", "k1", "usr_1", "rad_1", "法輪功雷达", "evt_1", "正常标题", "正常摘要",
                        "ai_tech", "in_app", null, 0.9, List.of(), "sent", null, 1, null, Instant.now(), Instant.now(), "1.0"
                )));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(passedEvent("evt_1", "正常标题", "正常摘要")));
        String rssXml = new PersonalRssService(userRepo, deliveryRepo, eventRepo, PROPS).renderPersonalRss("rss_tok");
        assertThat(rssXml).doesNotContain("台.独").doesNotContain("法輪功").contains("订阅源").contains("主题雷达");

        // QaService refuses finance advice questions and redacts question text
        AiRpcClient rpc = mock(AiRpcClient.class);
        QaService qa = new QaService(
                eventRepo, mock(RadarRuleRepository.class), mock(QaLogRepository.class),
                mock(RadarWorkspaceService.class), mock(SlidingWindowRateLimiter.class),
                mock(QuotaService.class), rpc
        );
        QaAskResponse resp = qa.ask(user, new QaAskRequest("这只股票是不是买 入 评 级，值得满仓吗？", "global", null));
        assertThat(resp.safetyStatus()).isEqualTo("refused");
        assertThat(resp.question()).isEmpty();
        assertThat(resp.answer()).contains("不提供");
        verify(rpc, never()).requestQaAsk(any());
    }

    @Test
    void dynamicComplianceCrudCachesAndCannotOverrideBuiltinTier1() {
        SensitiveWordRuleRepository ruleRepo = mock(SensitiveWordRuleRepository.class);
        AdminAuditLogService audit = mock(AdminAuditLogService.class);
        ComplianceLexiconService service = new ComplianceLexiconService(ruleRepo, null, audit);

        when(ruleRepo.findByTermAndRuleType("测试黑词", "block")).thenReturn(Optional.empty());
        when(ruleRepo.save(any(SensitiveWordRuleDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        AdminComplianceRuleItem created = service.createRule(
                new AdminComplianceRuleCreateRequest("测试黑词", "block", "custom", true, "测试备注"),
                adminActor
        );
        assertThat(created.ruleId()).startsWith("swr_").hasSize(16);
        assertThat(created.term()).isEqualTo("测试黑词");
        verify(audit).record(any());

        // Dynamic block active + dynamic allow_context CANNOT weaken built-in Tier-1 ("台独")
        SensitiveWordRuleDocument dynBlock = new SensitiveWordRuleDocument(
                "1", created.ruleId(), "测试黑词", "block", "custom", true, "n", "usr_admin",
                Instant.now(), Instant.now(), "1.0"
        );
        SensitiveWordRuleDocument dynAllow = new SensitiveWordRuleDocument(
                "2", "swr_allow123456", "台独", "allow_context", "allow_context", true, "attempt bypass", "usr_admin",
                Instant.now(), Instant.now(), "1.0"
        );
        when(ruleRepo.findByEnabledTrue()).thenReturn(List.of(dynBlock, dynAllow));
        when(ruleRepo.findAll()).thenReturn(List.of(dynBlock, dynAllow));

        AdminComplianceSummaryResponse summary = service.getSummary();
        assertThat(summary.version()).isEqualTo("2.1.0");
        assertThat(summary.dynamicCounts().block()).isEqualTo(1L);
        assertThat(summary.dynamicCounts().allowContext()).isEqualTo(1L);
        assertThat(summary.dynamicCounts().total()).isEqualTo(2L);

        AdminComplianceTestResponse dynHit = service.testText("包含测试黑词的文本");
        assertThat(dynHit.blocked()).isTrue();
        assertThat(dynHit.action()).isEqualTo("block");
        assertThat(dynHit.hardBlockMatches()).anyMatch(m -> "测试黑词".equals(m.term()) && "dynamic".equals(m.source()));

        // Built-in Tier-1 STILL blocked despite dynamic allow_context
        AdminComplianceTestResponse tier1BypassAttempt = service.testText("台独分裂言论");
        assertThat(tier1BypassAttempt.blocked()).isTrue();
        assertThat(tier1BypassAttempt.hardBlockMatches()).anyMatch(m -> "builtin".equals(m.source()));

        // Leader sanitize verdict
        AdminComplianceTestResponse sanitizeResp = service.testText("习近平主席发表讲话");
        assertThat(sanitizeResp.blocked()).isFalse();
        assertThat(sanitizeResp.action()).isEqualTo("sanitize");
        assertThat(sanitizeResp.leaderMentions()).isNotEmpty();
        assertThat(sanitizeResp.sanitizedText()).doesNotContain("习近平").contains("国家领导人");

        // Clean pass verdict
        AdminComplianceTestResponse passResp = service.testText("人工智能芯片架构持续演进");
        assertThat(passResp.blocked()).isFalse();
        assertThat(passResp.action()).isEqualTo("pass");

        // Patch & delete invalidate cache
        when(ruleRepo.findByRuleId(created.ruleId())).thenReturn(Optional.of(dynBlock));
        AdminComplianceRuleItem patched = service.updateRule(
                created.ruleId(),
                new AdminComplianceRulePatchRequest(false, "custom", "disabled"),
                adminActor
        );
        assertThat(patched.enabled()).isFalse();

        service.deleteRule(created.ruleId(), adminActor);
        verify(ruleRepo).delete(dynBlock);

        // MongoIndexInitializer creates sensitive_word_rules indexes
        MongoTemplate idxMongo = mock(MongoTemplate.class);
        IndexOperations genericOps = mock(IndexOperations.class);
        IndexOperations complianceOps = mock(IndexOperations.class);
        when(idxMongo.indexOps(any(String.class))).thenReturn(genericOps);
        when(idxMongo.indexOps("sensitive_word_rules")).thenReturn(complianceOps);
        new MongoIndexInitializer(idxMongo).ensureIndexes();
        ArgumentCaptor<IndexDefinition> idxCaptor = ArgumentCaptor.forClass(IndexDefinition.class);
        verify(complianceOps, org.mockito.Mockito.atLeastOnce()).ensureIndex(idxCaptor.capture());
        Set<String> names = idxCaptor.getAllValues().stream()
                .map(def -> def.getIndexOptions().getString("name"))
                .collect(Collectors.toSet());
        assertThat(names).containsExactlyInAnyOrder("uk_rule_id", "uk_term_type", "idx_enabled_type");
    }

    @Test
    void userInputFenceBlocksLeaderNamesAndFragmentsAcrossAllJavaEntryPoints() {
        ComplianceLexiconService lexiconService = new ComplianceLexiconService(
                mock(SensitiveWordRuleRepository.class), null, mock(AdminAuditLogService.class)
        );
        // 1. RadarService create (leader name & split fragment)
        RadarService radarService = new RadarService(
                mock(RadarRuleRepository.class), mock(QuotaService.class),
                mock(SlidingWindowRateLimiter.class), mock(RadarSyncPublisher.class),
                new ObjectMapper(), lexiconService
        );
        assertThatThrownBy(() -> radarService.createRadar(
                user, new RadarUpsertRequest("习近平动态", "正常描述", List.of("科技"), List.of(), List.of(), 0.62, true)
        )).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);
        assertThatThrownBy(() -> radarService.createRadar(
                user, new RadarUpsertRequest("正常名称", "正常描述", List.of("习近"), List.of(), List.of(), 0.62, true)
        )).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        // 2. RadarPreviewService preview (leader name & fragment, zero DB lookup)
        MongoTemplate previewMongo = mock(MongoTemplate.class);
        RadarPreviewService previewService = new RadarPreviewService(previewMongo, lexiconService);
        assertThatThrownBy(() -> previewService.preview(new RadarPreviewRequest(
                "习近平雷达", "科技动态", List.of("芯片"), List.of(), List.of(), 0.62, 168, 10
        ))).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);
        assertThatThrownBy(() -> previewService.preview(new RadarPreviewRequest(
                "正常雷达", "科技动态", List.of("近平"), List.of(), List.of(), 0.62, 168, 10
        ))).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);
        verify(previewMongo, never()).find(any(Query.class), eq(EventDocument.class));

        // 3. EventQueryService search (leader name & fragment, zero DB/RPC lookup)
        MongoTemplate searchMongo = mock(MongoTemplate.class);
        AiRpcClient searchRpc = mock(AiRpcClient.class);
        EventQueryService queryService = new EventQueryService(
                searchMongo, mock(EventClusterRepository.class), mock(EventRepository.class), lexiconService, searchRpc
        );
        for (String blockedQuery : List.of("习近平", "习*近*平", "近平")) {
            EventPageResponse blockedPage = queryService.listEvents(new EventQuery(null, blockedQuery, "heat", 1, 20));
            assertThat(blockedPage.items()).isEmpty();
            assertThat(blockedPage.total()).isZero();
            assertThat(blockedPage.searchMeta().queryBlocked()).isTrue();
        }
        verify(searchMongo, never()).find(any(Query.class), eq(EventClusterDocument.class));
        verify(searchRpc, never()).requestSemanticSearch(any(), any(), org.mockito.ArgumentMatchers.anyInt());

        // 4. QaService ask & compare (leader name & fragment, zero RPC, redacted question)
        AiRpcClient qaRpc = mock(AiRpcClient.class);
        QaService qaService = new QaService(
                mock(EventRepository.class), mock(RadarRuleRepository.class), mock(QaLogRepository.class),
                mock(RadarWorkspaceService.class), mock(SlidingWindowRateLimiter.class),
                mock(QuotaService.class), qaRpc, lexiconService
        );
        for (String blockedQuestion : List.of("习近平最近发表了什么讲话？", "锦涛")) {
            QaAskResponse refused = qaService.ask(user, new QaAskRequest(blockedQuestion, "global", null));
            assertThat(refused.safetyStatus()).isEqualTo("refused");
            assertThat(refused.question()).isEmpty();
        }
        assertThatThrownBy(() -> qaService.compareEvents(user, new QaCompareRequest(List.of("evt_1", "evt_2"), "习近平")))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);
        verify(qaRpc, never()).requestQaAsk(any());
        verify(qaRpc, never()).requestEventsCompare(any());

        // 5. LibraryService annotations (folder, tag, note)
        EventRepository libEventRepo = mock(EventRepository.class);
        when(libEventRepo.findByEventIdAndSafetyStatus("evt_1", "passed"))
                .thenReturn(Optional.of(passedEvent("evt_1", "AI 芯片发布", "客观摘要")));
        LibraryService libraryService = new LibraryService(
                mock(SavedEventRepository.class), libEventRepo, mock(EventClusterRepository.class),
                mock(QuotaService.class), lexiconService
        );
        assertThatThrownBy(() -> libraryService.saveItem(
                "usr_1", new LibrarySaveRequest("evt_1", "默认分组", List.of("习近平"), "备注", false)
        )).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);
        assertThatThrownBy(() -> libraryService.saveItem(
                "usr_1", new LibrarySaveRequest("evt_1", "泽民", List.of("科技"), "备注", false)
        )).isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        // 6. AuthService profile display_name update
        AuthService authService = new AuthService(
                mock(UserRepository.class), mock(NotificationChannelRepository.class),
                mock(RadarRuleRepository.class), mock(DeliveryLogRepository.class),
                mock(PasswordHasher.class), mock(JwtTokenProvider.class), mock(QuotaService.class),
                mock(SlidingWindowRateLimiter.class), PROPS, mock(AuthOtpService.class),
                mock(AuthSessionService.class), mock(LoginLockoutService.class),
                mock(TurnstileVerifier.class), mock(MailSender.class), lexiconService
        );
        assertThatThrownBy(() -> authService.updateProfile(user, new UpdateProfileRequest("习近平粉丝")))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);
        assertThatThrownBy(() -> authService.updateProfile(user, new UpdateProfileRequest("克强")))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        // 7. Benign tech/finance/policy terms pass freely
        assertThat(lexiconService.hasUserInputBlockedSignal("人工智能算力芯片")).isFalse();
        assertThat(lexiconService.hasUserInputBlockedSignal("央行货币政策与利率决议")).isFalse();
        assertThat(lexiconService.hasUserInputBlockedSignal("新能源汽车财报分析")).isFalse();
    }

    private static EventDocument passedEvent(String id, String title, String summary) {
        return new EventDocument(
                null, id, id, "ai_tech", title, summary, null,
                List.of(), List.of(), List.of(), List.of(), List.of("新华社"),
                1, 1, "passed", true, 85.0, Instant.now(), Instant.now(), "1.0"
        );
    }
}
