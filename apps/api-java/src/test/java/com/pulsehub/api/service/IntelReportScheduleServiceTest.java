package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.IntelReportDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.QuotaUsageDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.ReportTemplateDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.RedisStreamPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.notification.ExternalNotificationDispatcher;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.IntelReportRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.ReportTemplateRepository;
import com.pulsehub.api.repository.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

class IntelReportScheduleServiceTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    // 2026-12-21 is a Monday; 09:30 Asia/Shanghai == 01:30Z
    private static final Instant MONDAY_0930_CST = Instant.parse("2026-12-21T01:30:00Z");
    // 2026-12-22 is a Tuesday; 09:30 Asia/Shanghai == 01:30Z
    private static final Instant TUESDAY_0930_CST = Instant.parse("2026-12-22T01:30:00Z");

    private MongoTemplate mongoTemplate;
    private IntelReportRepository reportRepository;
    private RadarRuleRepository radarRuleRepository;
    private ReportTemplateRepository reportTemplateRepository;
    private EventRepository eventRepository;
    private EventClusterRepository eventClusterRepository;
    private UserRepository userRepository;
    private NotificationChannelRepository channelRepository;
    private DeliveryLogRepository deliveryLogRepository;
    private EffectivePlanService effectivePlanService;
    private QuotaService quotaService;
    private RedisStreamPublisher streamPublisher;
    private ObjectMapper objectMapper;
    private ExternalNotificationDispatcher dispatcher;
    private PulseHubProperties properties;

    @BeforeEach
    void setUp() {
        mongoTemplate = mock(MongoTemplate.class);
        reportRepository = mock(IntelReportRepository.class);
        radarRuleRepository = mock(RadarRuleRepository.class);
        reportTemplateRepository = mock(ReportTemplateRepository.class);
        eventRepository = mock(EventRepository.class);
        eventClusterRepository = mock(EventClusterRepository.class);
        userRepository = mock(UserRepository.class);
        channelRepository = mock(NotificationChannelRepository.class);
        deliveryLogRepository = mock(DeliveryLogRepository.class);
        effectivePlanService = mock(EffectivePlanService.class);
        quotaService = mock(QuotaService.class);
        streamPublisher = mock(RedisStreamPublisher.class);
        objectMapper = new ObjectMapper();
        dispatcher = mock(ExternalNotificationDispatcher.class);
        properties = new PulseHubProperties(
                "0.12", "test", "nosql", "http://127.0.0.1:8080", "https://pulsehub.example",
                List.of(), null, null, null, null
        );

        when(userRepository.findByUserId("usr_1")).thenReturn(Optional.of(new UserDocument(
                "m1", "usr_1", "ws_1", "alice@pulsehub.local", "Alice", "hash",
                "user", "pro", List.of(), null, "active", MONDAY_0930_CST, MONDAY_0930_CST, "1.0"
        )));
        when(effectivePlanService.resolvePlanTier("usr_1", "pro")).thenReturn("pro");
        when(quotaService.consume("usr_1", "pro", QuotaMetric.RADAR_DIGESTS)).thenReturn(new QuotaUsageDocument(
                "q1", "usr_1", "2026-12-21", "radar_digests", 1, 20, MONDAY_0930_CST, "1.0"
        ));
        when(reportRepository.save(any(IntelReportDocument.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private IntelReportScheduleService serviceAt(Instant fixedInstant) {
        return new IntelReportScheduleService(
                mongoTemplate,
                reportRepository,
                radarRuleRepository,
                reportTemplateRepository,
                eventRepository,
                eventClusterRepository,
                userRepository,
                channelRepository,
                deliveryLogRepository,
                effectivePlanService,
                quotaService,
                streamPublisher,
                objectMapper,
                dispatcher,
                properties,
                null,
                Clock.fixed(fixedInstant, SHANGHAI)
        );
    }

    @Test
    void weeklyMondayRadarSkipsOnTuesdayAndEnqueuesWithCustomTemplateOnMonday() throws Exception {
        RadarRuleDocument weeklyRadar = scheduledRadar("rad_w1", "weekly_monday", "09:00", "custom", "tpl_1", true);
        when(mongoTemplate.find(any(Query.class), eq(RadarRuleDocument.class))).thenReturn(List.of(weeklyRadar));

        // Tuesday: must skip completely (no CAS, no quota, no publish)
        serviceAt(TUESDAY_0930_CST).pollAndEnqueueDueScheduledReports();
        verify(mongoTemplate, never()).findAndModify(any(), any(), any(), eq(RadarRuleDocument.class));
        verify(quotaService, never()).consume(any(), any(), any());
        verify(streamPublisher, never()).publish(any(), any());

        // Monday: CAS succeeds, 1 passed event, custom template snapshot persisted & published
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RadarRuleDocument.class)))
                .thenReturn(weeklyRadar);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(new Document("event_id", "evt_1")));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq(SafetyStatus.PASSED.getValue())))
                .thenReturn(List.of(passedEvent("evt_1")));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(passedCluster("evt_1")));
        when(reportTemplateRepository.findByTemplateIdAndUserId("tpl_1", "usr_1"))
                .thenReturn(Optional.of(new ReportTemplateDocument(
                        "mt1", "tpl_1", "usr_1", "ws_1", "半导体跟踪模板", "desc",
                        List.of("产能动态", "风险提示"), "客观克制", "重点看交付",
                        MONDAY_0930_CST, MONDAY_0930_CST, "1.0"
                )));

        serviceAt(MONDAY_0930_CST).pollAndEnqueueDueScheduledReports();

        ArgumentCaptor<IntelReportDocument> reportCaptor = ArgumentCaptor.forClass(IntelReportDocument.class);
        verify(reportRepository).save(reportCaptor.capture());
        IntelReportDocument saved = reportCaptor.getValue();
        assertThat(saved.status()).isEqualTo(IntelReportDocument.STATUS_QUEUED);
        assertThat(saved.generationId()).matches("gen_[0-9a-f]{12}");
        assertThat(saved.leaseExpiresAt()).isNull();
        assertThat(saved.triggerType()).isEqualTo(IntelReportDocument.TRIGGER_SCHEDULED);
        assertThat(saved.notifyExternalOnComplete()).isTrue();
        assertThat(saved.templateType()).isEqualTo("custom");
        assertThat(saved.customTemplateId()).isEqualTo("tpl_1");
        assertThat(saved.templateName()).isEqualTo("半导体跟踪模板");
        assertThat(saved.customSections()).containsExactly("产能动态", "风险提示");
        assertThat(saved.focusNote()).isEqualTo("重点看交付");

        ArgumentCaptor<StreamEnvelope> envCaptor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(streamPublisher).publish(eq(StreamTopics.REPORT_REQUESTS), envCaptor.capture());
        JsonNode payload = objectMapper.readTree(envCaptor.getValue().payload());
        assertThat(payload.get("generation_id").asText()).isEqualTo(saved.generationId());
        assertThat(payload.get("custom_template_id").asText()).isEqualTo("tpl_1");
        assertThat(payload.get("template_name").asText()).isEqualTo("半导体跟踪模板");
        assertThat(payload.get("custom_sections").get(0).asText()).isEqualTo("产能动态");
        assertThat(payload.get("custom_tone").asText()).isEqualTo("客观克制");
    }

    @Test
    void zeroEventsSilentlySkipsWithoutConsumingQuotaOrCallingQueue() {
        RadarRuleDocument dailyRadar = scheduledRadar("rad_d1", "daily", "09:00", "weekly_brief", null, false);
        when(mongoTemplate.find(any(Query.class), eq(RadarRuleDocument.class))).thenReturn(List.of(dailyRadar));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RadarRuleDocument.class)))
                .thenReturn(dailyRadar);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of());

        serviceAt(TUESDAY_0930_CST).pollAndEnqueueDueScheduledReports();

        verify(quotaService, never()).consume(any(), any(), any());
        verify(reportRepository, never()).save(any());
        verify(streamPublisher, never()).publish(any(), any());
    }

    @Test
    void deletedCustomTemplateFallsBackToWeeklyBriefAndQuotaExceededSkipsCleanly() {
        RadarRuleDocument radar = scheduledRadar("rad_fb", "daily", "09:00", "custom", "tpl_deleted", false);
        when(mongoTemplate.find(any(Query.class), eq(RadarRuleDocument.class))).thenReturn(List.of(radar));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RadarRuleDocument.class)))
                .thenReturn(radar);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(new Document("event_id", "evt_1")));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq(SafetyStatus.PASSED.getValue())))
                .thenReturn(List.of(passedEvent("evt_1")));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(passedCluster("evt_1")));
        when(reportTemplateRepository.findByTemplateIdAndUserId("tpl_deleted", "usr_1"))
                .thenReturn(Optional.empty());

        serviceAt(TUESDAY_0930_CST).pollAndEnqueueDueScheduledReports();

        ArgumentCaptor<IntelReportDocument> reportCaptor = ArgumentCaptor.forClass(IntelReportDocument.class);
        verify(reportRepository).save(reportCaptor.capture());
        assertThat(reportCaptor.getValue().templateType()).isEqualTo("weekly_brief");
        assertThat(reportCaptor.getValue().customTemplateId()).isNull();

        // Now verify publish failure refunds quota & marks failed
        when(streamPublisher.publish(eq(StreamTopics.REPORT_REQUESTS), any()))
                .thenThrow(new RuntimeException("redis down"));
        serviceAt(TUESDAY_0930_CST).pollAndEnqueueDueScheduledReports();
        verify(quotaService).refund("usr_1", "2026-12-21", QuotaMetric.RADAR_DIGESTS);
        ArgumentCaptor<Query> rollbackQueryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).updateFirst(rollbackQueryCaptor.capture(), any(Update.class), eq(IntelReportDocument.class));
        assertThat(rollbackQueryCaptor.getValue().getQueryObject()).containsKey("generation_id");
    }

    @Test
    void deliversCompletedScheduledReportToScopedExternalChannelsWithIdempotencyAndQuotaCheck() {
        IntelReportDocument completed = new IntelReportDocument(
                "m1", "rpt_sched_1", "usr_1", "ws_1", "本周 AI 供应链专题研报", "weekly_brief",
                "radar", "rad_1", List.of("evt_1"), null, "本期核心结论摘要",
                List.of(), List.of(), List.of(), null, "deepseek-chat",
                1000, 500, 1500, 0.001, 0.007, MONDAY_0930_CST, MONDAY_0930_CST, "1.0",
                IntelReportDocument.STATUS_COMPLETED, null, null, "AI 供应链", "2026-12-21", false,
                null, null, List.of(), null, IntelReportDocument.TRIGGER_SCHEDULED, true, null
        );
        when(mongoTemplate.find(any(Query.class), eq(IntelReportDocument.class))).thenReturn(List.of(completed));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(IntelReportDocument.class)))
                .thenReturn(completed);
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq(SafetyStatus.PASSED.getValue())))
                .thenReturn(List.of(passedEvent("evt_1")));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(passedCluster("evt_1")));

        RadarRuleDocument radar = new RadarRuleDocument(
                "mr1", "rad_1", "usr_1", "ws_1", "AI 供应链", List.of("AI"), List.of(),
                List.of(), List.of(), List.of(), "AI 供应链", List.of(), null, 0.62, true,
                null, null, null, null, false, "08:00", null, List.of("nch_ok"),
                "synced", MONDAY_0930_CST, MONDAY_0930_CST, MONDAY_0930_CST, "1.0"
        );
        when(radarRuleRepository.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(radar));

        NotificationChannelDocument inApp = new NotificationChannelDocument(
                "c0", "nch_in", "usr_1", "ws_1", "in_app", "站内", "in_app", "", true, false,
                MONDAY_0930_CST, MONDAY_0930_CST, "1.0");
        NotificationChannelDocument scopedWebhook = new NotificationChannelDocument(
                "c1", "nch_ok", "usr_1", "ws_1", "feishu", "飞书群", "mask1", "enc1", true, true,
                MONDAY_0930_CST, MONDAY_0930_CST, "1.0");
        NotificationChannelDocument unscopedWebhook = new NotificationChannelDocument(
                "c2", "nch_skip", "usr_1", "ws_1", "wecom", "企微群", "mask2", "enc2", true, true,
                MONDAY_0930_CST, MONDAY_0930_CST, "1.0");
        when(channelRepository.findByUserIdAndEnabledTrueOrderByCreatedAtAsc("usr_1"))
                .thenReturn(List.of(inApp, scopedWebhook, unscopedWebhook));
        when(deliveryLogRepository.existsByIdempotencyKey("report_ext:rpt_sched_1:nch_ok")).thenReturn(false);
        when(dispatcher.dispatch(eq(scopedWebhook), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new ExternalNotificationDispatcher.DispatchResult(true, null));

        serviceAt(MONDAY_0930_CST).pollAndDeliverCompletedScheduledReports();

        verify(quotaService).consume("usr_1", "pro", QuotaMetric.WEBHOOK_PUSHES);
        ArgumentCaptor<String> msgCaptor = ArgumentCaptor.forClass(String.class);
        verify(dispatcher).dispatch(eq(scopedWebhook), anyString(), msgCaptor.capture(), anyString(), anyString());
        assertThat(msgCaptor.getValue())
                .contains("行业周报")
                .contains("本期核心结论摘要")
                .contains("https://pulsehub.example/reports?reportId=rpt_sched_1");
        verify(dispatcher, never()).dispatch(eq(unscopedWebhook), anyString(), anyString(), anyString(), anyString());

        ArgumentCaptor<DeliveryLogDocument> logCaptor = ArgumentCaptor.forClass(DeliveryLogDocument.class);
        verify(deliveryLogRepository).save(logCaptor.capture());
        assertThat(logCaptor.getValue().idempotencyKey()).isEqualTo("report_ext:rpt_sched_1:nch_ok");
        assertThat(logCaptor.getValue().alertType()).isEqualTo("report_ready");
        assertThat(logCaptor.getValue().status()).isEqualTo("sent");
    }

    @Test
    void externalNotificationUsesSmartTruncationTemplateLabelAndTopTakeawayPreview() {
        String longSummary = "本周多个开源推理框架发布新版本，通过低比特量化和算子融合显著降低显存占用与单次调用延迟 [A1-S1]。"
                + "同时头部云厂商持续推进多区域高可用部署方案，并公布了详细的性能压测与迁移指南。";
        IntelReportDocument completed = new IntelReportDocument(
                "m1", "rpt_sched_fmt", "usr_1", "ws_1", "政策合规跟踪", "policy_compliance",
                "radar", "rad_1", List.of("evt_1"), null, longSummary,
                List.of(),
                List.of(new IntelReportDocument.ReportBulletPoint(
                        "行业普遍优先落地可审计的本地推理方案【A1-S2】。", "A1-S2", "evt_1"
                )),
                List.of(), null, "deepseek-chat",
                1000, 500, 1500, 0.001, 0.007, MONDAY_0930_CST, MONDAY_0930_CST, "1.0",
                IntelReportDocument.STATUS_COMPLETED, null, null, "政策雷达", "2026-12-21", false,
                null, null, List.of(), null, IntelReportDocument.TRIGGER_SCHEDULED, true, null
        );
        when(mongoTemplate.find(any(Query.class), eq(IntelReportDocument.class))).thenReturn(List.of(completed));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(IntelReportDocument.class)))
                .thenReturn(completed);
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq(SafetyStatus.PASSED.getValue())))
                .thenReturn(List.of(passedEvent("evt_1")));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(passedCluster("evt_1")));
        when(radarRuleRepository.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.empty());

        NotificationChannelDocument webhook = new NotificationChannelDocument(
                "c1", "nch_ok", "usr_1", "ws_1", "feishu", "飞书群", "mask1", "enc1", true, true,
                MONDAY_0930_CST, MONDAY_0930_CST, "1.0");
        when(channelRepository.findByUserIdAndEnabledTrueOrderByCreatedAtAsc("usr_1")).thenReturn(List.of(webhook));
        when(deliveryLogRepository.existsByIdempotencyKey("report_ext:rpt_sched_fmt:nch_ok")).thenReturn(false);
        when(dispatcher.dispatch(eq(webhook), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new ExternalNotificationDispatcher.DispatchResult(true, null));

        serviceAt(MONDAY_0930_CST).pollAndDeliverCompletedScheduledReports();

        ArgumentCaptor<String> subjectCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> msgCaptor = ArgumentCaptor.forClass(String.class);
        verify(dispatcher).dispatch(eq(webhook), subjectCaptor.capture(), msgCaptor.capture(), anyString(), anyString());

        assertThat(subjectCaptor.getValue()).contains("定时政策合规简报");
        assertThat(msgCaptor.getValue())
                .contains("定时政策合规简报已生成")
                .contains("核心摘要：")
                .contains("核心结论：行业普遍优先落地可审计的本地推理方案。")
                .doesNotContain("[A1-S1]")
                .doesNotContain("【A1-S2】");
    }

    @Test
    void blocksExternalDeliveryWhenReportTitleHitsSensitiveGuard() {
        IntelReportDocument unsafe = new IntelReportDocument(
                "m1", "rpt_unsafe", "usr_1", "ws_1", "台.独违规研报", "weekly_brief",
                "radar", "rad_1", List.of("evt_1"), null, "摘要",
                List.of(), List.of(), List.of(), null, "deepseek-chat",
                100, 50, 150, 0.001, 0.007, MONDAY_0930_CST, MONDAY_0930_CST, "1.0",
                IntelReportDocument.STATUS_COMPLETED, null, null, "雷达", "2026-12-21", false,
                null, null, List.of(), null, IntelReportDocument.TRIGGER_SCHEDULED, true, null
        );
        when(mongoTemplate.find(any(Query.class), eq(IntelReportDocument.class))).thenReturn(List.of(unsafe));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(IntelReportDocument.class)))
                .thenReturn(unsafe);

        serviceAt(MONDAY_0930_CST).pollAndDeliverCompletedScheduledReports();
        verify(dispatcher, never()).dispatch(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void blocksExternalDeliveryWhenSourceEventIsNoLongerPassed() {
        IntelReportDocument completed = new IntelReportDocument(
                "m1", "rpt_event_blocked", "usr_1", "ws_1", "正常标题", "weekly_brief",
                "radar", "rad_1", List.of("evt_1", "evt_2"), null, "正常摘要",
                List.of(), List.of(), List.of(), null, "deepseek-chat",
                100, 50, 150, 0.001, 0.007, MONDAY_0930_CST, MONDAY_0930_CST, "1.0",
                IntelReportDocument.STATUS_COMPLETED, null, null, "雷达", "2026-12-21", false,
                null, null, List.of(), null, IntelReportDocument.TRIGGER_SCHEDULED, true, null
        );
        when(mongoTemplate.find(any(Query.class), eq(IntelReportDocument.class))).thenReturn(List.of(completed));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(IntelReportDocument.class)))
                .thenReturn(completed);
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq(SafetyStatus.PASSED.getValue())))
                .thenReturn(List.of(passedEvent("evt_1")));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(passedCluster("evt_1")));

        serviceAt(MONDAY_0930_CST).pollAndDeliverCompletedScheduledReports();
        verify(dispatcher, never()).dispatch(any(), anyString(), anyString(), anyString(), anyString());
        verify(quotaService, never()).consume(eq("usr_1"), anyString(), eq(QuotaMetric.WEBHOOK_PUSHES));
    }

    @Test
    void blocksExternalDeliveryWhenReportContainsInvestmentAdviceSignal() {
        IntelReportDocument adviceReport = new IntelReportDocument(
                "m1", "rpt_advice", "usr_1", "ws_1", "本周市场观察", "weekly_brief",
                "radar", "rad_1", List.of("evt_1"), null, "建议买入某科技股，目标价120元",
                List.of(), List.of(), List.of(), null, "deepseek-chat",
                100, 50, 150, 0.001, 0.007, MONDAY_0930_CST, MONDAY_0930_CST, "1.0",
                IntelReportDocument.STATUS_COMPLETED, null, null, "雷达", "2026-12-21", false,
                null, null, List.of(), null, IntelReportDocument.TRIGGER_SCHEDULED, true, null
        );
        when(mongoTemplate.find(any(Query.class), eq(IntelReportDocument.class))).thenReturn(List.of(adviceReport));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(IntelReportDocument.class)))
                .thenReturn(adviceReport);
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq(SafetyStatus.PASSED.getValue())))
                .thenReturn(List.of(passedEvent("evt_1")));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(passedCluster("evt_1")));

        serviceAt(MONDAY_0930_CST).pollAndDeliverCompletedScheduledReports();
        verify(dispatcher, never()).dispatch(any(), anyString(), anyString(), anyString(), anyString());
        verify(quotaService, never()).consume(eq("usr_1"), anyString(), eq(QuotaMetric.WEBHOOK_PUSHES));
    }

    @Test
    void skipsExternalDeliveryCleanlyWhenWebhookQuotaExceeded() {
        IntelReportDocument completed = new IntelReportDocument(
                "m1", "rpt_q", "usr_1", "ws_1", "正常定时研报", "weekly_brief",
                "radar", "rad_1", List.of("evt_1"), null, "正常摘要",
                List.of(), List.of(), List.of(), null, "deepseek-chat",
                100, 50, 150, 0.001, 0.007, MONDAY_0930_CST, MONDAY_0930_CST, "1.0",
                IntelReportDocument.STATUS_COMPLETED, null, null, "雷达", "2026-12-21", false,
                null, null, List.of(), null, IntelReportDocument.TRIGGER_SCHEDULED, true, null
        );
        when(mongoTemplate.find(any(Query.class), eq(IntelReportDocument.class))).thenReturn(List.of(completed));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(IntelReportDocument.class)))
                .thenReturn(completed);
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq(SafetyStatus.PASSED.getValue())))
                .thenReturn(List.of(passedEvent("evt_1")));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(passedCluster("evt_1")));
        when(radarRuleRepository.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.empty());

        NotificationChannelDocument webhook = new NotificationChannelDocument(
                "c1", "nch_1", "usr_1", "ws_1", "feishu", "飞书群", "mask1", "enc1", true, true,
                MONDAY_0930_CST, MONDAY_0930_CST, "1.0");
        when(channelRepository.findByUserIdAndEnabledTrueOrderByCreatedAtAsc("usr_1")).thenReturn(List.of(webhook));
        when(quotaService.consume("usr_1", "pro", QuotaMetric.WEBHOOK_PUSHES))
                .thenThrow(new PulseHubException(ErrorCode.QUOTA_EXCEEDED, "limit reached"));

        serviceAt(MONDAY_0930_CST).pollAndDeliverCompletedScheduledReports();

        verify(dispatcher, never()).dispatch(any(), anyString(), anyString(), anyString(), anyString());
        ArgumentCaptor<DeliveryLogDocument> logCaptor = ArgumentCaptor.forClass(DeliveryLogDocument.class);
        verify(deliveryLogRepository).save(logCaptor.capture());
        assertThat(logCaptor.getValue().status()).isEqualTo("skipped");
    }

    @Test
    void scheduledReportInheritsPersonalizationAndDegradesUnsafeCustomStyleNote() throws Exception {
        RadarRuleDocument personalized = new RadarRuleDocument(
                "m_pers", "rad_pers", "usr_1", "ws_1", "深度跟踪雷达",
                List.of("芯片"), List.of(), List.of(), List.of(), List.of(),
                "芯片产业链", List.of("ai_tech"), null, 0.62, true,
                null, null, null, null, false, "08:00", null, List.of(),
                "synced", MONDAY_0930_CST, MONDAY_0930_CST, MONDAY_0930_CST, "1.0",
                true, "daily", "09:00", "weekly_brief", null, false, null,
                "analyst", "deep", "优先列举客观财务指标与时间线"
        );
        when(mongoTemplate.find(any(Query.class), eq(RadarRuleDocument.class))).thenReturn(List.of(personalized));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RadarRuleDocument.class)))
                .thenReturn(personalized);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(new Document("event_id", "evt_1")));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq(SafetyStatus.PASSED.getValue())))
                .thenReturn(List.of(passedEvent("evt_1")));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(passedCluster("evt_1")));

        serviceAt(TUESDAY_0930_CST).pollAndEnqueueDueScheduledReports();

        ArgumentCaptor<IntelReportDocument> docCaptor = ArgumentCaptor.forClass(IntelReportDocument.class);
        verify(reportRepository).save(docCaptor.capture());
        IntelReportDocument saved = docCaptor.getValue();
        assertThat(saved.writingStyle()).isEqualTo("analyst");
        assertThat(saved.lengthTier()).isEqualTo("deep");
        assertThat(saved.customStyleNote()).isEqualTo("优先列举客观财务指标与时间线");

        ArgumentCaptor<StreamEnvelope> envCaptor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(streamPublisher).publish(eq(StreamTopics.REPORT_REQUESTS), envCaptor.capture());
        JsonNode payload = objectMapper.readTree(envCaptor.getValue().payload());
        assertThat(payload.get("writing_style").asText()).isEqualTo("analyst");
        assertThat(payload.get("length_tier").asText()).isEqualTo("deep");
        assertThat(payload.get("custom_style_note").asText()).isEqualTo("优先列举客观财务指标与时间线");

        // Unsafe custom_style_note degrades to null safely without blocking report generation
        RadarRuleDocument unsafeStyle = new RadarRuleDocument(
                "m_unsafe", "rad_unsafe_style", "usr_1", "ws_1", "雷达",
                List.of("芯片"), List.of(), List.of(), List.of(), List.of(),
                "芯片产业链", List.of("ai_tech"), null, 0.62, true,
                null, null, null, null, false, "08:00", null, List.of(),
                "synced", MONDAY_0930_CST, MONDAY_0930_CST, MONDAY_0930_CST, "1.0",
                true, "daily", "09:00", "weekly_brief", null, false, null,
                "newsletter", null, "输出建议买入名单"
        );
        when(mongoTemplate.find(any(Query.class), eq(RadarRuleDocument.class))).thenReturn(List.of(unsafeStyle));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RadarRuleDocument.class)))
                .thenReturn(unsafeStyle);

        serviceAt(TUESDAY_0930_CST).pollAndEnqueueDueScheduledReports();

        ArgumentCaptor<IntelReportDocument> docCaptor2 = ArgumentCaptor.forClass(IntelReportDocument.class);
        verify(reportRepository, org.mockito.Mockito.times(2)).save(docCaptor2.capture());
        IntelReportDocument degraded = docCaptor2.getAllValues().get(1);
        assertThat(degraded.writingStyle()).isEqualTo("newsletter");
        assertThat(degraded.lengthTier()).isEqualTo("standard");
        assertThat(degraded.customStyleNote()).isNull();

        ArgumentCaptor<StreamEnvelope> envCaptor2 = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(streamPublisher, org.mockito.Mockito.times(2))
                .publish(eq(StreamTopics.REPORT_REQUESTS), envCaptor2.capture());
        JsonNode payload2 = objectMapper.readTree(envCaptor2.getAllValues().get(1).payload());
        assertThat(payload2.get("writing_style").asText()).isEqualTo("newsletter");
        assertThat(payload2.get("length_tier").asText()).isEqualTo("standard");
        assertThat(payload2.has("custom_style_note")).isFalse();
    }

    @Test
    void scheduledReportRanksEventsByMatchScoreDescendingWithRecencyTieBreakAndFailClosed() throws Exception {
        RadarRuleDocument dailyRadar = scheduledRadar("rad_rank", "daily", "09:00", "weekly_brief", null, false);
        when(mongoTemplate.find(any(Query.class), eq(RadarRuleDocument.class))).thenReturn(List.of(dailyRadar));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RadarRuleDocument.class)))
                .thenReturn(dailyRadar);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(
                        new Document("event_id", "evt_low_new").append("match_score", 0.52),
                        new Document("event_id", "evt_missing_a"),
                        new Document("event_id", "evt_high_old").append("match_score", 0.94),
                        new Document("event_id", "evt_blocked").append("match_score", 0.99),
                        new Document("event_id", "evt_missing_b").append("match_score", null)
                ));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq(SafetyStatus.PASSED.getValue())))
                .thenReturn(List.of(
                        passedEvent("evt_low_new"),
                        passedEvent("evt_missing_a"),
                        passedEvent("evt_high_old"),
                        passedEvent("evt_missing_b")
                ));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(
                        passedCluster("evt_low_new"),
                        passedCluster("evt_missing_a"),
                        passedCluster("evt_high_old"),
                        passedCluster("evt_missing_b")
                ));

        serviceAt(TUESDAY_0930_CST).pollAndEnqueueDueScheduledReports();

        ArgumentCaptor<IntelReportDocument> captor = ArgumentCaptor.forClass(IntelReportDocument.class);
        verify(reportRepository).save(captor.capture());
        assertThat(captor.getValue().sourceEventIds())
                .containsExactly("evt_high_old", "evt_low_new", "evt_missing_a", "evt_missing_b");

        ArgumentCaptor<Query> logQueryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).find(logQueryCaptor.capture(), eq(Document.class), eq("delivery_logs"));
        assertThat(logQueryCaptor.getValue().getFieldsObject().get("event_id")).isEqualTo(1);
        assertThat(logQueryCaptor.getValue().getFieldsObject().get("match_score")).isEqualTo(1);
    }

    private static RadarRuleDocument scheduledRadar(
            String radarId,
            String frequency,
            String time,
            String templateType,
            String customTemplateId,
            boolean notifyExternal
    ) {
        return new RadarRuleDocument(
                "m_" + radarId, radarId, "usr_1", "ws_1", "重点半导体雷达",
                List.of("芯片"), List.of(), List.of(), List.of(), List.of(),
                "芯片产业链", List.of("ai_tech"), null, 0.62, true,
                null, null, null, null, false, "08:00", null, List.of(),
                "synced", MONDAY_0930_CST, MONDAY_0930_CST, MONDAY_0930_CST, "1.0",
                true, frequency, time, templateType, customTemplateId, notifyExternal, null
        );
    }

    private static EventDocument passedEvent(String eventId) {
        return new EventDocument(
                "me_" + eventId, eventId, eventId, "ai_tech", "芯片产能动态", "客观导语", null,
                List.of(), List.of(), List.of(), List.of(), List.of("信源A"),
                2, 2, SafetyStatus.PASSED.getValue(), true, 85.0,
                MONDAY_0930_CST, MONDAY_0930_CST, "1.0"
        );
    }

    private static EventClusterDocument passedCluster(String clusterId) {
        return new EventClusterDocument(
                "mc_" + clusterId, clusterId, "ai_tech", "芯片产能动态", null,
                2, 2, List.of("s1"), List.of("信源A"), List.of("a1"), List.of(),
                85.0, SafetyStatus.PASSED.getValue(), null, "ready",
                MONDAY_0930_CST, MONDAY_0930_CST, MONDAY_0930_CST, "1.0"
        );
    }
}
