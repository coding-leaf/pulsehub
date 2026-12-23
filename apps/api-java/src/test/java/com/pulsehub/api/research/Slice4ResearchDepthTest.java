package com.pulsehub.api.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.LibraryExportRequest;
import com.pulsehub.api.api.dto.NotificationPageResponse;
import com.pulsehub.api.api.dto.NotificationQuery;
import com.pulsehub.api.api.dto.QaAskRequest;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.api.dto.QaCompareRequest;
import com.pulsehub.api.api.dto.QaCompareResponse;
import com.pulsehub.api.api.dto.RadarDigestArchiveResponse;
import com.pulsehub.api.api.dto.SourceDirectoryResponse;
import com.pulsehub.api.api.dto.TopicHubResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarDigestDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SavedEventDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.notification.ExternalNotificationDispatcher;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.notification.NotificationInboxService;
import com.pulsehub.api.notification.RadarMatchDeliveryService;
import com.pulsehub.api.notification.WebhookClient;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.QaLogRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.SavedEventRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.SecretBox;
import com.pulsehub.api.service.ComplianceLexiconService;
import com.pulsehub.api.service.DiscoveryService;
import com.pulsehub.api.service.LibraryService;
import com.pulsehub.api.service.QaService;
import com.pulsehub.api.service.RadarDigestService;
import com.pulsehub.api.service.RadarWorkspaceService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

class Slice4ResearchDepthTest {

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
    void libraryExportDoesNotConsumeQuotaWhenNoPassedEventsExist() {
        SavedEventRepository savedRepo = mock(SavedEventRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        QuotaService quota = mock(QuotaService.class);

        SavedEventDocument blockedOnly = new SavedEventDocument(
                "1", "sav_1", "usr_1", "evt_blocked", "evt_blocked", "归档", List.of(), "", false,
                Instant.now(), Instant.now(), "1.0"
        );
        when(savedRepo.findByUserIdOrderByPinnedDescUpdatedAtDesc("usr_1")).thenReturn(List.of(blockedOnly));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(List.of());
        when(clusterRepo.findByClusterIdIn(anyCollection())).thenReturn(List.of());

        LibraryService service = new LibraryService(savedRepo, eventRepo, clusterRepo, quota, null);
        assertThatThrownBy(() -> service.exportMarkdown(user, new LibraryExportRequest(null, "归档", null)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NO_PASSED_EVENTS);
        verify(quota, never()).consume(any(), any(), any());
    }

    @Test
    void digestArchiveExcludesBlockedEventsAndSanitizesLeaderNames() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        MongoTemplate mongo = mock(MongoTemplate.class);
        RadarDigestService service = new RadarDigestService(
                radarRepo, mock(DeliveryLogRepository.class), eventRepo,
                mock(NotificationChannelRepository.class), mock(UserRepository.class),
                mongo, mock(QuotaService.class), mock(SlidingWindowRateLimiter.class),
                mock(AiRpcClient.class), mock(ExternalNotificationDispatcher.class), PROPS
        );

        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(
                new RadarRuleDocument("r1", "rad_1", "usr_1", "usr_1", "科技", List.of("AI"), List.of(),
                        "AI", List.of(), null, 0.62, true, null, Instant.now(), Instant.now(), "1.0")
        ));
        RadarDigestDocument okDigest = new RadarDigestDocument(
                "d1", "dig_ok", "rad_1", "usr_1", "习近平主席关注算力",
                List.of(new RadarRuleDocument.RadarDigestSnapshot.DigestKeyChange("习/近/平强调创新", "evt_ok", "A1-S1")),
                List.of(), 1, List.of("evt_ok"), "gpt-4o-mini", Instant.now(), "1.0"
        );
        RadarDigestDocument staleDigest = new RadarDigestDocument(
                "d2", "dig_stale", "rad_1", "usr_1", "旧简报", List.of(), List.of(),
                1, List.of("evt_blocked"), "gpt-4o-mini", Instant.now().minusSeconds(60), "1.0"
        );
        when(mongo.find(any(Query.class), eq(RadarDigestDocument.class))).thenReturn(List.of(okDigest, staleDigest));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(passedEvent("evt_ok", "ai_tech", "算力发展", "摘要", 85.0, Instant.now())));

        RadarDigestArchiveResponse archive = service.listDigestArchive(user, "rad_1", 20);
        assertThat(archive.total()).isEqualTo(1L);
        assertThat(archive.items().get(0).digestId()).isEqualTo("dig_ok");
        assertThat(archive.items().get(0).summary()).doesNotContain("习近平").contains("国家领导人");
        assertThat(archive.items().get(0).keyChanges().get(0).fact()).doesNotContain("习/近/平").contains("国家领导人");
    }

    @Test
    void evolutionAndHeatSpikeAlertsPersistMetadataPrefixExternalsAndExposeInInbox() {
        EventRepository eventRepo = mock(EventRepository.class);
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        MongoTemplate mongo = mock(MongoTemplate.class);
        QuotaService quota = mock(QuotaService.class);
        SecretBox secretBox = new SecretBox(PROPS);
        MailSender mailSender = mock(MailSender.class);
        when(mailSender.send(any())).thenReturn(new MailSender.MailSendResult(true, "ok"));
        when(deliveryRepo.save(any(DeliveryLogDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        when(eventRepo.findByEventIdAndSafetyStatus("evt_1", "passed"))
                .thenReturn(Optional.of(passedEvent("evt_1", "ai_tech", "芯片突破", "摘要", 90.0, Instant.now())));
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(
                new RadarRuleDocument("r1", "rad_1", "usr_1", "usr_1", "芯片雷达", List.of("芯片"), List.of(),
                        "芯片", List.of(), null, 0.62, true, null, Instant.now(), Instant.now(), "1.0")
        ));
        when(userRepo.findByUserId("usr_1")).thenReturn(Optional.of(
                new UserDocument("u1", "usr_1", "usr_1", "u@b.com", "用户", "h", "user", "beta_free",
                        List.of(), "tok", "active", Instant.now(), Instant.now(), "1.0")
        ));
        when(channelRepo.findByUserIdAndEnabledTrueOrderByCreatedAtAsc("usr_1")).thenReturn(List.of(
                new NotificationChannelDocument("c1", "nch_mail", "usr_1", "usr_1", "email", "邮箱",
                        "a***@b.com", secretBox.encrypt("alice@example.com"), true, false,
                        Instant.now(), Instant.now(), "1.0",
                        "realtime", "daily", "08:30", null, null, false, "22:00", "08:00")
        ));

        RadarMatchDeliveryService service = new RadarMatchDeliveryService(
                new ObjectMapper(), eventRepo, radarRepo, userRepo, channelRepo, deliveryRepo,
                mongo, quota, secretBox, mock(WebhookClient.class), mailSender, PROPS
        );
        service.processMatchEnvelope(new StreamEnvelope(
                "m_evo", "radar.match", StreamEnvelope.SCHEMA_VERSION, Instant.now(), "tr_1", "worker-py",
                "{\"user_id\":\"usr_1\",\"radar_id\":\"rad_1\",\"event_id\":\"evt_1\",\"match_score\":0.89,\"matched_terms\":[\"芯片\"],\"idempotency_key\":\"rm:usr_1:rad_1:evt_1:evo:2\",\"alert_type\":\"evolution_update\",\"alert_reason\":\"新增多源进展，事件更新至第 2 版\"}"
        ));

        ArgumentCaptor<DeliveryLogDocument> logCaptor = ArgumentCaptor.forClass(DeliveryLogDocument.class);
        verify(deliveryRepo).save(logCaptor.capture());
        assertThat(logCaptor.getValue().idempotencyKey()).isEqualTo("rm:usr_1:rad_1:evt_1:evo:2:email:nch_mail");
        assertThat(logCaptor.getValue().alertType()).isEqualTo("evolution_update");
        assertThat(logCaptor.getValue().alertReason()).isEqualTo("新增多源进展，事件更新至第 2 版");

        ArgumentCaptor<MailSender.MailMessage> mailCaptor = ArgumentCaptor.forClass(MailSender.MailMessage.class);
        verify(mailSender).send(mailCaptor.capture());
        assertThat(mailCaptor.getValue().subject()).startsWith("【进展更新】");
        assertThat(mailCaptor.getValue().textBody()).contains("新增多源进展，事件更新至第 2 版");

        // Inbox exposes alert_type & alert_reason
        NotificationInboxService inbox = new NotificationInboxService(
                mongo, deliveryRepo, eventRepo, channelRepo, secretBox, mailSender,
                mock(WebhookClient.class), mock(SlidingWindowRateLimiter.class), PROPS
        );
        when(mongo.count(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(1L);
        when(deliveryRepo.countByUserIdAndChannelTypeAndReadAtIsNull("usr_1", "in_app")).thenReturn(1L);
        when(mongo.find(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(List.of(logCaptor.getValue()));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(passedEvent("evt_1", "ai_tech", "芯片突破", "摘要", 90.0, Instant.now())));

        NotificationPageResponse page = inbox.listNotifications(new NotificationQuery("usr_1", false, null, "all", null, 1, 20));
        assertThat(page.items().get(0).alertType()).isEqualTo("evolution_update");
        assertThat(page.items().get(0).alertReason()).isEqualTo("新增多源进展，事件更新至第 2 版");
    }

    @Test
    void multiTurnQaHistoryAndEventsCompareEnforceModerationAndSanitization() {
        EventRepository eventRepo = mock(EventRepository.class);
        AiRpcClient rpc = mock(AiRpcClient.class);
        QuotaService quota = mock(QuotaService.class);
        QaService qa = new QaService(
                eventRepo, mock(RadarRuleRepository.class), mock(QaLogRepository.class),
                mock(RadarWorkspaceService.class), mock(SlidingWindowRateLimiter.class), quota, rpc
        );

        // 1. Blocked history turn rejected before RPC/quota
        QaAskResponse refusedHist = qa.ask(user, new QaAskRequest(
                "继续分析后续影响", "global", null,
                List.of(new QaAskRequest.QaTurn("包含台.独词汇", "回答"))
        ));
        assertThat(refusedHist.safetyStatus()).isEqualTo("refused");
        verifyNoInteractions(rpc);

        // 2. Valid history forwarded & leader sanitized
        when(rpc.requestQaAsk(any())).thenReturn(new QaAskResponse(
                "qa_1", "global", null, "后续呢？", "稳步推进", List.of(), List.of(), false, "passed", Instant.now()
        ));
        qa.ask(user, new QaAskRequest(
                "后续呢？", "global", null,
                List.of(new QaAskRequest.QaTurn("习近平主席会议要点", "推动科技创新"))
        ));
        ArgumentCaptor<AiRpcClient.QaAskRpcRequest> qaCap = ArgumentCaptor.forClass(AiRpcClient.QaAskRpcRequest.class);
        verify(rpc).requestQaAsk(qaCap.capture());
        assertThat(qaCap.getValue().history()).hasSize(1);
        assertThat(qaCap.getValue().history().get(0).question()).doesNotContain("习近平").contains("国家领导人");

        // 3. Compare rejects <2 distinct ids & moderates focus & investment advice
        assertThatThrownBy(() -> qa.compareEvents(user, new QaCompareRequest(List.of("evt_1", "evt_1"), null)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> qa.compareEvents(user, new QaCompareRequest(List.of("evt_1", "evt_2"), "台.独")))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);
        QaCompareResponse financeRefusal = qa.compareEvents(user, new QaCompareRequest(List.of("evt_1", "evt_2"), "哪个值得买入评级"));
        assertThat(financeRefusal.safetyStatus()).isEqualTo("refused");

        // 4. Compare succeeds with passed events and sanitizes response
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(List.of(
                passedEvent("evt_1", "ai_tech", "事件1", "导语1", 80.0, Instant.now()),
                passedEvent("evt_2", "business_industry", "事件2", "导语2", 82.0, Instant.now())
        ));
        when(rpc.requestEventsCompare(any())).thenReturn(new QaCompareResponse(
                "ok", "passed", "习近平主席关注对比", "两项事件均推动算力生态演进。",
                List.of("共同聚焦算力成本"),
                List.of(new QaCompareResponse.KeyDifference("路径", "开源与闭源路线分化", List.of("A1-S1"))),
                List.of(new QaCompareResponse.EventMatrixRow("evt_1", "事件1", "ai_tech", 80.0, "核心结论")),
                List.of(new CitationDto("A1-S1", "art_1", "https://example.com/1", "新华社", "报道1", "摘录1", "evt_1")),
                "gpt-4o-mini"
        ));
        QaCompareResponse compared = qa.compareEvents(user, new QaCompareRequest(List.of("evt_1", "evt_2"), "比较政策路径"));
        assertThat(compared.status()).isEqualTo("ok");
        assertThat(compared.title()).doesNotContain("习近平").contains("国家领导人");
        assertThat(compared.citations()).hasSize(1);
    }

    @Test
    void discoverySourceDirectoryAndTopicHubEnforceFailClosedAndHideSecrets() {
        MongoTemplate mongo = mock(MongoTemplate.class);
        DiscoveryService service = new DiscoveryService(mongo, (ComplianceLexiconService) null);
        Instant now = Instant.now();

        // 1. Source Directory hides proxy/secret fields, computes 7d counts and health status
        when(mongo.find(any(Query.class), eq(Document.class), eq("sources"))).thenReturn(List.of(
                new Document("source_id", "src_ok").append("name", "新华社").append("default_channel_key", "policy_macro")
                        .append("region", "domestic").append("connector_type", "rss").append("circuit_state", "closed")
                        .append("failure_count", 0).append("last_fetched_at", Date.from(now)),
                new Document("source_id", "src_cool").append("name", "HN").append("default_channel_key", "ai_tech")
                        .append("region", "overseas").append("connector_type", "rss").append("circuit_state", "open")
                        .append("failure_count", 5).append("circuit_open_until", Date.from(now.plusSeconds(600)))
        ));
        when(mongo.find(any(Query.class), eq(Document.class), eq("events"))).thenReturn(List.of(
                new Document("title", "政策发布").append("summary_lead", "摘要").append("source_names", List.of("新华社")),
                new Document("title", "台.独违规").append("summary_lead", "摘要").append("source_names", List.of("新华社"))
        ));
        SourceDirectoryResponse dir = service.getSourceDirectory(null, null);
        assertThat(dir.total()).isEqualTo(2L);
        assertThat(dir.items().get(0).status()).isEqualTo("healthy");
        assertThat(dir.items().get(0).recentEventCount7d()).isEqualTo(1L);
        assertThat(dir.items().get(1).status()).isEqualTo("cooldown");

        // 2. Topic Hub blocks sensitive and bare leader topics fail-closed
        TopicHubResponse blockedTopic = service.getTopicHub("习近平", 20);
        assertThat(blockedTopic.blocked()).isTrue();
        assertThat(blockedTopic.items()).isEmpty();
        assertThat(service.getTopicHub("台.独", 20).blocked()).isTrue();

        // 3. Normal topic aggregates channels and 7d Asia/Shanghai trend
        ZoneId shanghai = ZoneId.of("Asia/Shanghai");
        LocalDate shToday = LocalDate.now(shanghai);
        Instant morningSh = ZonedDateTime.of(shToday, LocalTime.of(3, 30), shanghai).toInstant();
        when(mongo.find(any(Query.class), eq(EventDocument.class))).thenReturn(List.of(
                passedEvent("evt_1", "ai_tech", "DeepSeek 新进展", "开源推理优化", 80.0, morningSh),
                passedEvent("evt_2", "business_industry", "DeepSeek 商业化", "云厂商接入", 90.0, morningSh),
                passedEvent("evt_bad", "ai_tech", "DeepSeek 台.独混入", "摘要", 99.0, morningSh)
        ));
        TopicHubResponse hub = service.getTopicHub("DeepSeek", 20);
        assertThat(hub.blocked()).isFalse();
        assertThat(hub.totalEvents()).isEqualTo(2L);
        assertThat(hub.channels()).hasSize(2);
        assertThat(hub.dailyTrend())
                .filteredOn(p -> p.date().equals(shToday.toString()))
                .singleElement()
                .satisfies(p -> {
                    assertThat(p.count()).isEqualTo(2L);
                    assertThat(p.avgHeat()).isEqualTo(85.0);
                });
    }

    private static EventDocument passedEvent(
            String id,
            String channelKey,
            String title,
            String summary,
            double heat,
            Instant ts
    ) {
        return new EventDocument(
                null, id, id, channelKey, title, summary, null,
                List.of(), List.of(), List.of(), List.of(), List.of("新华社"),
                1, 1, "passed", true, heat, ts, ts, "1.0"
        );
    }
}
