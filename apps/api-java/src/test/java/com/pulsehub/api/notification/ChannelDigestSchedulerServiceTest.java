package com.pulsehub.api.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.ChannelDigestNowResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

class ChannelDigestSchedulerServiceTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final PulseHubProperties PROPS = new PulseHubProperties(
            "0.1.0", "test", "nosql",
            "http://127.0.0.1:8080", "http://127.0.0.1:5173",
            List.of("http://127.0.0.1:5173"),
            new PulseHubProperties.SecurityProperties("test-jwt-secret-key-32-bytes-minimum", 86400L, "", "", ""),
            null,
            new PulseHubProperties.WebhookProperties(false),
            null
    );

    @Test
    void dueScheduleAndWindowSelectionRespectFrequencyAndAtomicClaim() {
        // 2026-12-21 is Monday; 2026-12-26 is Saturday.
        ZonedDateTime monday0830 = ZonedDateTime.of(LocalDate.of(2026, 12, 21), LocalTime.of(8, 30), SHANGHAI);
        ZonedDateTime saturday0900 = ZonedDateTime.of(LocalDate.of(2026, 12, 26), LocalTime.of(9, 0), SHANGHAI);
        ZonedDateTime tuesday0829 = ZonedDateTime.of(LocalDate.of(2026, 12, 22), LocalTime.of(8, 29), SHANGHAI);
        ZonedDateTime tuesday0900 = ZonedDateTime.of(LocalDate.of(2026, 12, 22), LocalTime.of(9, 0), SHANGHAI);

        NotificationChannelDocument legacyEmail = new NotificationChannelDocument(
                "c1", "nch_mail", "usr_1", "usr_1", "email", "主邮箱",
                "a***@b.com", "enc", true, true, monday0830.toInstant(), monday0830.toInstant(), "1.0"
        );
        NotificationChannelDocument weekdaysEmail = new NotificationChannelDocument(
                "c2", "nch_wd", "usr_1", "usr_1", "email", "工作日邮箱",
                "a***@b.com", "enc", true, true, monday0830.toInstant(), monday0830.toInstant(), "1.0",
                "digest_only", "weekdays", "08:30", null, null, false, "22:00", "08:00"
        );
        NotificationChannelDocument weeklyEmail = new NotificationChannelDocument(
                "c3", "nch_wk", "usr_1", "usr_1", "email", "周报邮箱",
                "a***@b.com", "enc", true, true, monday0830.toInstant(), monday0830.toInstant(), "1.0",
                "digest_only", "weekly_monday", "08:30", null, null, false, "22:00", "08:00"
        );
        NotificationChannelDocument alreadySent = new NotificationChannelDocument(
                "c4", "nch_sent", "usr_1", "usr_1", "email", "已发邮箱",
                "a***@b.com", "enc", true, true, monday0830.toInstant(), monday0830.toInstant(), "1.0",
                "digest_only", "daily", "08:30", "2026-12-21", null, false, "22:00", "08:00"
        );

        // Legacy email with null push_mode defaults to digest_only / daily / 08:30
        assertThat(legacyEmail.effectivePushMode()).isEqualTo("digest_only");
        assertThat(ChannelDigestSchedulerService.isDue(legacyEmail, monday0830, "2026-12-21", "08:30")).isTrue();
        assertThat(ChannelDigestSchedulerService.isDue(legacyEmail, tuesday0829, "2026-12-22", "08:29")).isFalse();
        assertThat(ChannelDigestSchedulerService.isDue(alreadySent, monday0830, "2026-12-21", "08:30")).isFalse();

        // weekdays: Monday uses 72h, Tuesday uses 24h, Saturday skipped
        assertThat(ChannelDigestSchedulerService.isDue(weekdaysEmail, monday0830, "2026-12-21", "08:30")).isTrue();
        assertThat(ChannelDigestSchedulerService.isDue(weekdaysEmail, saturday0900, "2026-12-26", "09:00")).isFalse();
        assertThat(Duration.between(
                ChannelDigestSchedulerService.resolveWindowStart(weekdaysEmail, monday0830),
                monday0830.toInstant()
        )).isEqualTo(Duration.ofHours(72));
        assertThat(Duration.between(
                ChannelDigestSchedulerService.resolveWindowStart(weekdaysEmail, tuesday0900),
                tuesday0900.toInstant()
        )).isEqualTo(Duration.ofHours(24));

        // weekly_monday: only Monday, 7d window
        assertThat(ChannelDigestSchedulerService.isDue(weeklyEmail, monday0830, "2026-12-21", "08:30")).isTrue();
        assertThat(ChannelDigestSchedulerService.isDue(weeklyEmail, tuesday0900, "2026-12-22", "09:00")).isFalse();
        assertThat(Duration.between(
                ChannelDigestSchedulerService.resolveWindowStart(weeklyEmail, monday0830),
                monday0830.toInstant()
        )).isEqualTo(Duration.ofDays(7));
    }

    @Test
    void scheduledPollAssemblesGroupedFailClosedZeroTokenDigestAndSkipsDuplicateClaim() {
        ZonedDateTime nowShanghai = ZonedDateTime.of(LocalDate.of(2026, 12, 23), LocalTime.of(9, 0), SHANGHAI);
        Instant now = nowShanghai.toInstant();

        MongoTemplate mongo = mock(MongoTemplate.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        QuotaService quota = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        ExternalNotificationDispatcher dispatcher = mock(ExternalNotificationDispatcher.class);

        NotificationChannelDocument emailCh = new NotificationChannelDocument(
                "c1", "nch_mail", "usr_1", "usr_1", "email", "主邮箱",
                "a***@b.com", "enc", true, true, now, now, "1.0"
        );
        NotificationChannelDocument casLostCh = new NotificationChannelDocument(
                "c2", "nch_mail_lost", "usr_1", "usr_1", "email", "并发邮箱",
                "b***@b.com", "enc", true, true, now, now, "1.0"
        );
        when(mongo.find(any(Query.class), eq(NotificationChannelDocument.class)))
                .thenReturn(List.of(emailCh, casLostCh));
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(NotificationChannelDocument.class)))
                .thenReturn(emailCh)
                .thenReturn(null);

        when(userRepo.findByUserId("usr_1")).thenReturn(Optional.of(new UserDocument(
                "u1", "usr_1", "usr_1", "alice@example.com", "Alice", "h", "user", "beta_free",
                List.of(), "tok", "active", now, now, "1.0"
        )));

        RadarRuleDocument allowedRadar = new RadarRuleDocument(
                "r1", "rad_ai", "usr_1", "usr_1", "AI 雷达", List.of("AI"), List.of(),
                "AI", List.of(), 1L, 0.62, true, null, null, now,
                new RadarRuleDocument.RadarDigestSnapshot(
                        "dig_1", "今日重点聚焦开源推理降本 [A1-S1]", List.of(), List.of(), 2, List.of("evt_1"), now
                ),
                false, "08:00", null, List.of("nch_mail"), "synced", now, now, now, "1.0"
        );
        RadarRuleDocument routedElsewhere = new RadarRuleDocument(
                "r2", "rad_other", "usr_1", "usr_1", "其他雷达", List.of("芯片"), List.of(),
                "芯片", List.of(), 2L, 0.62, true, null, null, now, null,
                false, "08:00", null, List.of("nch_feishu_only"), "synced", now, now, now, "1.0"
        );
        when(radarRepo.findByUserIdOrderByCreatedAtDesc("usr_1")).thenReturn(List.of(allowedRadar, routedElsewhere));

        when(mongo.find(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(List.of(
                logEntry("d1", "rad_ai", "evt_1", "new_match", now),
                logEntry("d2", "rad_ai", "evt_1", "evolution_update", now.minusSeconds(60)), // duplicate evt_1
                logEntry("d3", "rad_ai", "evt_blocked", "new_match", now),
                logEntry("d4", "rad_ai", "evt_sensitive", "new_match", now),
                logEntry("d5", "rad_ai", "evt_report", "report_ready", now), // excluded alert type
                logEntry("d6", "rad_other", "evt_other_ch", "new_match", now) // routed to another channel
        ));

        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(List.of(
                passedEvent("evt_1", "开源推理框架更新", "降低显存占用 40% [A1-S1]。", 3),
                passedEvent("evt_sensitive", "包含台.独违规词", "违规内容", 1),
                passedEvent("evt_other_ch", "不应出现在邮件", "摘要", 1)
        ));
        when(dispatcher.dispatch(eq(emailCh), any(), any(), any(), any()))
                .thenReturn(new ExternalNotificationDispatcher.DispatchResult(true, null));
        when(deliveryRepo.save(any(DeliveryLogDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ChannelDigestSchedulerService service = new ChannelDigestSchedulerService(
                mongo, channelRepo, radarRepo, eventRepo, deliveryRepo, userRepo,
                quota, limiter, dispatcher, PROPS, null, Clock.fixed(now, ZoneOffset.UTC)
        );
        service.pollAndDeliverDueChannelDigests(nowShanghai);

        // Only 1 dispatch (emailCh; casLostCh returned null from CAS) and 1 webhook_pushes quota charged
        verify(quota, times(1)).consume("usr_1", "beta_free", QuotaMetric.WEBHOOK_PUSHES);
        ArgumentCaptor<String> subjectCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(dispatcher, times(1)).dispatch(eq(emailCh), subjectCaptor.capture(), bodyCaptor.capture(), any(), any());

        assertThat(subjectCaptor.getValue()).contains("1 个雷达 / 1 条进展");
        assertThat(bodyCaptor.getValue()).contains("AI 雷达（1 条）");
        assertThat(bodyCaptor.getValue()).contains("今日重点聚焦开源推理降本");
        assertThat(bodyCaptor.getValue()).contains("开源推理框架更新（3 源）");
        assertThat(bodyCaptor.getValue()).contains("降低显存占用 40%。");
        assertThat(bodyCaptor.getValue()).contains("http://127.0.0.1:5173/events/evt_1");
        assertThat(bodyCaptor.getValue()).doesNotContain("[A1-S1]");
        assertThat(bodyCaptor.getValue()).doesNotContain("台.独");
        assertThat(bodyCaptor.getValue()).doesNotContain("不应出现在邮件");

        ArgumentCaptor<DeliveryLogDocument> logCaptor = ArgumentCaptor.forClass(DeliveryLogDocument.class);
        verify(deliveryRepo).save(logCaptor.capture());
        assertThat(logCaptor.getValue().alertType()).isEqualTo("channel_digest");
        assertThat(logCaptor.getValue().idempotencyKey()).isEqualTo("ch_digest:nch_mail:2026-12-23");
    }

    @Test
    void scheduledPollSkipsSilentlyWhenZeroPassedHitsAndLogsSkippedOnQuotaExceeded() {
        ZonedDateTime nowShanghai = ZonedDateTime.of(LocalDate.of(2026, 12, 23), LocalTime.of(9, 0), SHANGHAI);
        Instant now = nowShanghai.toInstant();

        MongoTemplate mongo = mock(MongoTemplate.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        QuotaService quota = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        ExternalNotificationDispatcher dispatcher = mock(ExternalNotificationDispatcher.class);

        NotificationChannelDocument emailCh = new NotificationChannelDocument(
                "c1", "nch_mail", "usr_1", "usr_1", "email", "主邮箱",
                "a***@b.com", "enc", true, true, now, now, "1.0"
        );
        when(mongo.find(any(Query.class), eq(NotificationChannelDocument.class))).thenReturn(List.of(emailCh));
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(NotificationChannelDocument.class)))
                .thenReturn(emailCh);
        when(userRepo.findByUserId("usr_1")).thenReturn(Optional.of(new UserDocument(
                "u1", "usr_1", "usr_1", "alice@example.com", "Alice", "h", "user", "beta_free",
                List.of(), "tok", "active", now, now, "1.0"
        )));
        when(radarRepo.findByUserIdOrderByCreatedAtDesc("usr_1")).thenReturn(List.of(
                new RadarRuleDocument("r1", "rad_1", "usr_1", "usr_1", "AI", List.of("AI"), List.of(),
                        "AI", List.of(), null, 0.62, true, null, now, now, "1.0")
        ));
        when(mongo.find(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(List.of());

        ChannelDigestSchedulerService service = new ChannelDigestSchedulerService(
                mongo, channelRepo, radarRepo, eventRepo, deliveryRepo, userRepo,
                quota, limiter, dispatcher, PROPS, null, Clock.fixed(now, ZoneOffset.UTC)
        );
        service.pollAndDeliverDueChannelDigests(nowShanghai);

        verify(dispatcher, never()).dispatch(any(), any(), any(), any(), any());
        verify(quota, never()).consume(any(), any(), any());
        verify(deliveryRepo, never()).save(any());

        // Quota exceeded case records skipped log without dispatching
        when(mongo.find(any(Query.class), eq(DeliveryLogDocument.class)))
                .thenReturn(List.of(logEntry("d1", "rad_1", "evt_1", "new_match", now)));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(passedEvent("evt_1", "芯片进展", "摘要", 2)));
        doThrow(new PulseHubException(ErrorCode.QUOTA_EXCEEDED, "quota exceeded"))
                .when(quota).consume("usr_1", "beta_free", QuotaMetric.WEBHOOK_PUSHES);

        service.pollAndDeliverDueChannelDigests(nowShanghai);
        verify(dispatcher, never()).dispatch(any(), any(), any(), any(), any());
        ArgumentCaptor<DeliveryLogDocument> skippedCaptor = ArgumentCaptor.forClass(DeliveryLogDocument.class);
        verify(deliveryRepo).save(skippedCaptor.capture());
        assertThat(skippedCaptor.getValue().status()).isEqualTo("skipped");
        assertThat(skippedCaptor.getValue().alertType()).isEqualTo("channel_digest");
    }

    @Test
    void sendDigestNowEnforcesOwnershipDisabledAndManualIdempotencyKey() {
        Instant now = Instant.parse("2026-12-23T01:00:00Z");
        AuthenticatedUser user = new AuthenticatedUser("usr_1", "a@b.com", "user", "beta_free");

        MongoTemplate mongo = mock(MongoTemplate.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        QuotaService quota = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        ExternalNotificationDispatcher dispatcher = mock(ExternalNotificationDispatcher.class);

        ChannelDigestSchedulerService service = new ChannelDigestSchedulerService(
                mongo, channelRepo, radarRepo, eventRepo, deliveryRepo, userRepo,
                quota, limiter, dispatcher, PROPS, null, Clock.fixed(now, ZoneOffset.UTC)
        );

        when(channelRepo.findByChannelConfigIdAndUserId("nch_missing", "usr_1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.sendDigestNow(user, "nch_missing"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_FOUND);

        NotificationChannelDocument inApp = new NotificationChannelDocument(
                "c0", "nch_inapp", "usr_1", "usr_1", "in_app", "站内", "站内", null, true, true, now, now, "1.0"
        );
        when(channelRepo.findByChannelConfigIdAndUserId("nch_inapp", "usr_1")).thenReturn(Optional.of(inApp));
        assertThatThrownBy(() -> service.sendDigestNow(user, "nch_inapp"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        NotificationChannelDocument emailCh = new NotificationChannelDocument(
                "c1", "nch_mail", "usr_1", "usr_1", "email", "主邮箱",
                "a***@b.com", "enc", true, true, now, now, "1.0"
        );
        when(channelRepo.findByChannelConfigIdAndUserId("nch_mail", "usr_1")).thenReturn(Optional.of(emailCh));
        when(radarRepo.findByUserIdOrderByCreatedAtDesc("usr_1")).thenReturn(List.of(
                new RadarRuleDocument("r1", "rad_1", "usr_1", "usr_1", "AI", List.of("AI"), List.of(),
                        "AI", List.of(), null, 0.62, true, null, now, now, "1.0")
        ));
        when(mongo.find(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(List.of());

        ChannelDigestNowResponse emptyRes = service.sendDigestNow(user, "nch_mail");
        assertThat(emptyRes.delivered()).isFalse();
        assertThat(emptyRes.eventCount()).isZero();
        assertThat(emptyRes.message()).contains("未发送空汇总");
        verify(quota, never()).consume(any(), any(), any());

        when(mongo.find(any(Query.class), eq(DeliveryLogDocument.class)))
                .thenReturn(List.of(logEntry("d1", "rad_1", "evt_1", "new_match", now)));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(passedEvent("evt_1", "新模型发布", "摘要内容", 2)));
        when(dispatcher.dispatch(eq(emailCh), any(), any(), any(), any()))
                .thenReturn(new ExternalNotificationDispatcher.DispatchResult(true, null));

        ChannelDigestNowResponse sentRes = service.sendDigestNow(user, "nch_mail");
        assertThat(sentRes.delivered()).isTrue();
        assertThat(sentRes.eventCount()).isEqualTo(1);
        assertThat(sentRes.radarCount()).isEqualTo(1);
        ArgumentCaptor<DeliveryLogDocument> saved = ArgumentCaptor.forClass(DeliveryLogDocument.class);
        verify(deliveryRepo).save(saved.capture());
        assertThat(saved.getValue().idempotencyKey()).startsWith("ch_digest_manual:nch_mail:");
        assertThat(saved.getValue().alertType()).isEqualTo("channel_digest");
    }

    @Test
    void scheduledPollEnforcesEventClusterFailClosedBlocksInvestmentAdviceAndSmartTruncates() {
        ZonedDateTime nowShanghai = ZonedDateTime.of(LocalDate.of(2026, 12, 23), LocalTime.of(9, 0), SHANGHAI);
        Instant now = nowShanghai.toInstant();

        MongoTemplate mongo = mock(MongoTemplate.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        QuotaService quota = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        ExternalNotificationDispatcher dispatcher = mock(ExternalNotificationDispatcher.class);

        NotificationChannelDocument emailCh = new NotificationChannelDocument(
                "c1", "nch_mail", "usr_1", "usr_1", "email", "主邮箱",
                "a***@b.com", "enc", true, true, now, now, "1.0"
        );
        when(mongo.find(any(Query.class), eq(NotificationChannelDocument.class))).thenReturn(List.of(emailCh));
        when(mongo.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(NotificationChannelDocument.class)))
                .thenReturn(emailCh);
        when(userRepo.findByUserId("usr_1")).thenReturn(Optional.of(new UserDocument(
                "u1", "usr_1", "usr_1", "alice@example.com", "Alice", "h", "user", "beta_free",
                List.of(), "tok", "active", now, now, "1.0"
        )));
        RadarRuleDocument radar = new RadarRuleDocument(
                "r1", "rad_ai", "usr_1", "usr_1", "AI 雷达", List.of("AI"), List.of(),
                "AI", List.of(), 1L, 0.62, true, null, null, now,
                new RadarRuleDocument.RadarDigestSnapshot(
                        "dig_1", "建议买入该板块龙头股，目标价150元", List.of(), List.of(), 1, List.of("evt_ok"), now
                ),
                false, "08:00", null, List.of("nch_mail"), "synced", now, now, now, "1.0"
        );
        when(radarRepo.findByUserIdOrderByCreatedAtDesc("usr_1")).thenReturn(List.of(radar));
        when(mongo.find(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(List.of(
                logEntry("d1", "rad_ai", "evt_ok", "new_match", now),
                logEntry("d2", "rad_ai", "evt_missing_cluster", "new_match", now),
                logEntry("d3", "rad_ai", "evt_blocked_cluster", "new_match", now),
                logEntry("d4", "rad_ai", "evt_advice_event", "new_match", now),
                logEntry("d5", "rad_ai", "evt_sensitive_cluster_title", "new_match", now)
        ));

        String longSummary = "多家云厂商宣布在下一代推理集群中引入低比特量化技术，单机吞吐量预计提升两倍以上。"
                + "同时各厂商还将陆续开放基准评测工具、算子融合指南以及多区域高可用部署参考文档，供企业工程团队评估迁移成本与兼容性表现。";
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(List.of(
                passedEvent("evt_ok", "推理集群量化升级", longSummary, 3),
                passedEvent("evt_missing_cluster", "缺失聚类记录事件", "摘要", 1),
                passedEvent("evt_blocked_cluster", "聚类被拦截事件", "摘要", 1),
                passedEvent("evt_advice_event", "建议买入龙头股", "目标价 200 元", 1),
                passedEvent("evt_sensitive_cluster_title", "正常事件标题", "正常摘要", 1)
        ));
        when(clusterRepo.findByClusterIdIn(anyCollection())).thenReturn(List.of(
                cluster("evt_ok", "passed", "推理集群量化升级", now),
                cluster("evt_blocked_cluster", "blocked", "聚类被拦截事件", now),
                cluster("evt_sensitive_cluster_title", "passed", "台.独敏感聚类标题", now)
        ));
        when(dispatcher.dispatch(eq(emailCh), any(), any(), any(), any()))
                .thenReturn(new ExternalNotificationDispatcher.DispatchResult(true, null));
        when(deliveryRepo.save(any(DeliveryLogDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        ChannelDigestSchedulerService service = new ChannelDigestSchedulerService(
                mongo, channelRepo, radarRepo, eventRepo, clusterRepo, deliveryRepo, userRepo,
                quota, limiter, dispatcher, PROPS, null, Clock.fixed(now, ZoneOffset.UTC)
        );
        service.pollAndDeliverDueChannelDigests(nowShanghai);

        ArgumentCaptor<String> subjectCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(dispatcher, times(1)).dispatch(eq(emailCh), subjectCaptor.capture(), bodyCaptor.capture(), any(), any());

        assertThat(subjectCaptor.getValue()).contains("1 个雷达 / 1 条进展");
        assertThat(bodyCaptor.getValue())
                .contains("推理集群量化升级（3 源）")
                .doesNotContain("缺失聚类记录事件")
                .doesNotContain("聚类被拦截事件")
                .doesNotContain("建议买入")
                .doesNotContain("台.独")
                .doesNotContain("摘要：建议买入");
        assertThat(bodyCaptor.getValue()).contains("。");
        assertThat(bodyCaptor.getValue()).doesNotContain("。…");
    }

    private static EventClusterDocument cluster(String clusterId, String safetyStatus, String repTitle, Instant now) {
        return new EventClusterDocument(
                "mc_" + clusterId, clusterId, "ai_tech", repTitle, null,
                2, 2, List.of("s1"), List.of("信源A"), List.of("a1"), List.of(),
                80.0, safetyStatus, null, "ready", now, now, now, "1.0"
        );
    }

    private static DeliveryLogDocument logEntry(String id, String radarId, String eventId, String alertType, Instant ts) {
        return new DeliveryLogDocument(
                id, "dlv_" + id, "k_" + id, "usr_1", radarId, "雷达", eventId,
                "标题", "摘要", "ai_tech", "in_app", "nch_inapp", 0.85, List.of("AI"),
                "sent", null, 1, null, ts, ts, "1.0", alertType, null
        );
    }

    private static EventDocument passedEvent(String eventId, String title, String summaryLead, int distinctSources) {
        Instant now = Instant.now();
        return new EventDocument(
                "m_" + eventId, eventId, eventId, "ai_tech", title, summaryLead, null,
                List.of(), List.of(), List.of(), List.of(), List.of("新华社"), 2, distinctSources,
                "passed", true, 85.0, now, now, "1.0"
        );
    }
}
