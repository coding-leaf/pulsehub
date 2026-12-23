package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.IntelReportDtos.CreateReportShareRequest;
import com.pulsehub.api.api.dto.IntelReportDtos.CreateReportShareResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.DeleteReportResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.GenerateReportRequest;
import com.pulsehub.api.api.dto.IntelReportDtos.PublicShareResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportCitationDto;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportDetailResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportListResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.UpdateReportRequest;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.IntelReportDocument;
import com.pulsehub.api.domain.IntelReportDocument.ReportBulletPoint;
import com.pulsehub.api.domain.IntelReportDocument.ReportCitation;
import com.pulsehub.api.domain.IntelReportDocument.ReportSection;
import com.pulsehub.api.domain.QuotaUsageDocument;
import com.pulsehub.api.domain.ReportShareDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.RedisStreamPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.IntelReportRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.ReportShareRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

class IntelReportServiceTest {

    private IntelReportRepository reportRepository;
    private ReportShareRepository shareRepository;
    private EventRepository eventRepository;
    private EventClusterRepository eventClusterRepository;
    private RadarRuleRepository radarRuleRepository;
    private RadarDigestService radarDigestService;
    private UserRepository userRepository;
    private EffectivePlanService effectivePlanService;
    private QuotaService quotaService;
    private SlidingWindowRateLimiter rateLimiter;
    private RedisStreamPublisher streamPublisher;
    private ObjectMapper objectMapper;
    private MarkdownBriefRenderer markdownBriefRenderer;
    private MongoTemplate mongoTemplate;
    private IntelReportService service;

    private final AuthenticatedUser user = new AuthenticatedUser("usr_1", "alice@pulsehub.local", "user", "pro");

    @BeforeEach
    void setUp() {
        reportRepository = mock(IntelReportRepository.class);
        shareRepository = mock(ReportShareRepository.class);
        eventRepository = mock(EventRepository.class);
        eventClusterRepository = mock(EventClusterRepository.class);
        radarRuleRepository = mock(RadarRuleRepository.class);
        radarDigestService = mock(RadarDigestService.class);
        userRepository = mock(UserRepository.class);
        effectivePlanService = mock(EffectivePlanService.class);
        quotaService = mock(QuotaService.class);
        rateLimiter = mock(SlidingWindowRateLimiter.class);
        streamPublisher = mock(RedisStreamPublisher.class);
        objectMapper = new ObjectMapper();
        markdownBriefRenderer = new MarkdownBriefRenderer();
        mongoTemplate = mock(MongoTemplate.class);

        when(effectivePlanService.resolvePlanTier("usr_1", "pro")).thenReturn("pro");
        when(userRepository.findByUserId("usr_1")).thenReturn(Optional.of(new UserDocument(
                "m1", "usr_1", "ws_1", "alice@pulsehub.local", "Alice", "hash",
                "user", "pro", List.of(), null, "active", Instant.now(), Instant.now(), "1.0"
        )));
        when(quotaService.consume("usr_1", "pro", QuotaMetric.RADAR_DIGESTS)).thenReturn(new QuotaUsageDocument(
                "q1", "usr_1", "2026-12-23", "radar_digests", 1, 20, Instant.now(), "1.0"
        ));
        when(reportRepository.save(any(IntelReportDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        when(shareRepository.save(any(ReportShareDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        service = new IntelReportService(
                reportRepository,
                shareRepository,
                eventRepository,
                eventClusterRepository,
                radarRuleRepository,
                radarDigestService,
                userRepository,
                effectivePlanService,
                quotaService,
                rateLimiter,
                streamPublisher,
                objectMapper,
                markdownBriefRenderer,
                (ComplianceLexiconService) null,
                mongoTemplate
        );
    }

    @Test
    void generateReportEnqueuesAsyncJobAndPublishesStreamEnvelope() throws Exception {
        EventDocument evt1 = sampleEvent("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        EventClusterDocument cl1 = sampleCluster("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(cl1));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(evt1));

        ReportDetailResponse res = service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_1"), null, "重点关注设备交付"
        ));

        verify(rateLimiter).checkAllowed(RateLimitPolicies.REPORT_GENERATE, "usr_1");
        verify(quotaService).consume("usr_1", "pro", QuotaMetric.RADAR_DIGESTS);

        ArgumentCaptor<IntelReportDocument> captor = ArgumentCaptor.forClass(IntelReportDocument.class);
        verify(reportRepository).save(captor.capture());
        IntelReportDocument saved = captor.getValue();
        assertThat(saved.reportId()).startsWith("rpt_");
        assertThat(saved.generationId()).matches("gen_[0-9a-f]{12}");
        assertThat(saved.leaseExpiresAt()).isNull();
        assertThat(saved.status()).isEqualTo(IntelReportDocument.STATUS_QUEUED);
        assertThat(saved.title()).isEqualTo("行业周报（生成中…）");
        assertThat(saved.quotaDay()).isEqualTo("2026-12-23");
        assertThat(saved.quotaRefunded()).isFalse();
        assertThat(saved.executiveSummary()).isEmpty();
        assertThat(saved.sections()).isEmpty();
        assertThat(saved.keyTakeaways()).isEmpty();
        assertThat(saved.citations()).isEmpty();
        assertThat(saved.model()).isEmpty();
        assertThat(saved.totalTokens()).isZero();
        assertThat(saved.costUsd()).isZero();
        assertThat(saved.costCny()).isZero();

        ArgumentCaptor<StreamEnvelope> envCaptor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(streamPublisher).publish(eq(StreamTopics.REPORT_REQUESTS), envCaptor.capture());
        StreamEnvelope envelope = envCaptor.getValue();
        assertThat(envelope.eventType()).isEqualTo("report.generate");
        JsonNode payload = objectMapper.readTree(envelope.payload());
        assertThat(payload.get("report_id").asText()).isEqualTo(saved.reportId());
        assertThat(payload.get("generation_id").asText()).isEqualTo(saved.generationId());
        assertThat(payload.get("user_id").asText()).isEqualTo("usr_1");
        assertThat(payload.get("template_type").asText()).isEqualTo("weekly_brief");
        assertThat(payload.get("event_ids").get(0).asText()).isEqualTo("evt_1");
        assertThat(payload.get("focus_note").asText()).isEqualTo("重点关注设备交付");
        assertThat(payload.get("quota_day").asText()).isEqualTo("2026-12-23");

        assertThat(res.status()).isEqualTo(IntelReportDocument.STATUS_QUEUED);
        assertThat(res.executiveSummary()).isEmpty();
        assertThat(res.errorCode()).isNull();
        assertThat(res.errorMessage()).isNull();
    }

    @Test
    void generateReportMarksFailedAndRefundsQuotaWhenPublishThrows() {
        EventDocument evt1 = sampleEvent("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        EventClusterDocument cl1 = sampleCluster("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(cl1));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(evt1));
        when(streamPublisher.publish(eq(StreamTopics.REPORT_REQUESTS), any(StreamEnvelope.class)))
                .thenThrow(new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "Redis down"));

        assertThatThrownBy(() -> service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_1"), null, null
        )))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.DEPENDENCY_UNAVAILABLE));

        ArgumentCaptor<Query> rollbackQueryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).updateFirst(rollbackQueryCaptor.capture(), any(Update.class), eq(IntelReportDocument.class));
        assertThat(rollbackQueryCaptor.getValue().getQueryObject()).containsKey("generation_id");
        verify(quotaService).refund("usr_1", "2026-12-23", QuotaMetric.RADAR_DIGESTS);
    }

    @Test
    void generateReportRejectsBlockedEventsBeforeQuotaOrPublish() {
        EventClusterDocument blockedCluster = sampleCluster("evt_bad", SafetyStatus.BLOCKED.getValue(), "违规标题");
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(blockedCluster));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of());

        assertThatThrownBy(() -> service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_bad"), null, null
        )))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));

        verify(rateLimiter, never()).checkAllowed(any(), any());
        verify(quotaService, never()).consume(any(), any(), any());
        verify(streamPublisher, never()).publish(any(), any());
    }

    @Test
    void retryReportAllowedForFailedAndStaleGeneratingAndRefundsOnCasMiss() {
        EventDocument evt1 = sampleEvent("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件");
        EventClusterDocument cl1 = sampleCluster("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件");
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(cl1));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(evt1));

        Instant now = Instant.now();
        IntelReportDocument failed = reportWithStatus(
                "rpt_fail", IntelReportDocument.STATUS_FAILED, now, "PARSE_TRUNCATED", "截断失败",
                "gen_111111111111", null);
        when(reportRepository.findByReportIdAndUserId("rpt_fail", "usr_1")).thenReturn(Optional.of(failed));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(IntelReportDocument.class)))
                .thenAnswer(inv -> {
                    Update upd = inv.getArgument(1);
                    org.bson.Document setDoc = upd.getUpdateObject().get("$set", org.bson.Document.class);
                    return new IntelReportDocument(
                            "m_rpt_fail", "rpt_fail", "usr_1", "ws_1", "行业周报（生成中…）",
                            "weekly_brief", "events", null, List.of("evt_ok"), null,
                            "", List.of(), List.of(), List.of(), null,
                            "", 0, 0, 0, 0.0, 0.0, now, now, "1.0",
                            IntelReportDocument.STATUS_QUEUED, null, null, null, "2026-12-23", false,
                            null, null, List.of(), null, IntelReportDocument.TRIGGER_MANUAL, false, null,
                            setDoc.getString("generation_id"), setDoc.get("lease_expires_at", Instant.class)
                    );
                });

        ReportDetailResponse res = service.retryReport(user, "rpt_fail");
        assertThat(res.status()).isEqualTo(IntelReportDocument.STATUS_QUEUED);
        assertThat(res.errorCode()).isNull();

        ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(any(Query.class), updateCaptor.capture(), any(FindAndModifyOptions.class),
                eq(IntelReportDocument.class));
        org.bson.Document setDoc = updateCaptor.getValue().getUpdateObject().get("$set", org.bson.Document.class);
        String newGenId = setDoc.getString("generation_id");
        assertThat(newGenId).matches("gen_[0-9a-f]{12}").isNotEqualTo("gen_111111111111");
        assertThat(setDoc).containsKey("lease_expires_at");
        assertThat(setDoc.get("lease_expires_at")).isNull();

        ArgumentCaptor<StreamEnvelope> retryEnvCaptor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(streamPublisher).publish(eq(StreamTopics.REPORT_REQUESTS), retryEnvCaptor.capture());
        try {
            JsonNode retryPayload = objectMapper.readTree(retryEnvCaptor.getValue().payload());
            assertThat(retryPayload.get("generation_id").asText()).isEqualTo(newGenId);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }

        // Stale generating (> 6m) is eligible
        IntelReportDocument staleGen = reportWithStatus(
                "rpt_stale", IntelReportDocument.STATUS_GENERATING,
                now.minus(Duration.ofMinutes(6).plusSeconds(1)), null, null);
        IntelReportDocument staleRequeued = reportWithStatus(
                "rpt_stale", IntelReportDocument.STATUS_QUEUED, now, null, null);
        when(reportRepository.findByReportIdAndUserId("rpt_stale", "usr_1")).thenReturn(Optional.of(staleGen));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(IntelReportDocument.class)))
                .thenReturn(staleRequeued);

        ReportDetailResponse staleRes = service.retryReport(user, "rpt_stale");
        assertThat(staleRes.status()).isEqualTo(IntelReportDocument.STATUS_QUEUED);

        // Concurrent CAS miss refunds quota
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(IntelReportDocument.class)))
                .thenReturn(null);
        assertThatThrownBy(() -> service.retryReport(user, "rpt_fail"))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        verify(quotaService).refund("usr_1", "2026-12-23", QuotaMetric.RADAR_DIGESTS);
    }

    @Test
    void staleJobThresholdIsSixMinutes() {
        assertThat(IntelReportService.STALE_JOB_THRESHOLD).isEqualTo(Duration.ofMinutes(6));
        Instant now = Instant.now();
        IntelReportDocument active5m30s = reportWithStatus(
                "rpt_5m30", IntelReportDocument.STATUS_GENERATING,
                now.minus(Duration.ofMinutes(5).plusSeconds(30)), null, null);
        when(reportRepository.findByReportIdAndUserId("rpt_5m30", "usr_1")).thenReturn(Optional.of(active5m30s));

        assertThatThrownBy(() -> service.retryReport(user, "rpt_5m30"))
                .isInstanceOf(PulseHubException.class)
                .hasMessageContaining("不可重试");
        verify(quotaService, never()).consume(any(), any(), any());

        EventDocument evt1 = sampleEvent("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件");
        EventClusterDocument cl1 = sampleCluster("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件");
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(cl1));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(evt1));

        IntelReportDocument stale6m01s = reportWithStatus(
                "rpt_6m01", IntelReportDocument.STATUS_GENERATING,
                now.minus(Duration.ofMinutes(6).plusSeconds(1)), null, null);
        when(reportRepository.findByReportIdAndUserId("rpt_6m01", "usr_1")).thenReturn(Optional.of(stale6m01s));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(IntelReportDocument.class)))
                .thenReturn(reportWithStatus("rpt_6m01", IntelReportDocument.STATUS_QUEUED, now, null, null));

        ReportDetailResponse res = service.retryReport(user, "rpt_6m01");
        assertThat(res.status()).isEqualTo(IntelReportDocument.STATUS_QUEUED);
    }

    @Test
    void generateReportAndUpdateReportRejectInvestmentAdviceBeforeQuotaOrSave() {
        EventDocument evt1 = sampleEvent("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        EventClusterDocument cl1 = sampleCluster("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(cl1));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(evt1));

        assertThatThrownBy(() -> service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_1"), null, "请给出建议买入标的，目标价100元"
        )))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.SAFETY_BLOCKED));
        verify(rateLimiter, never()).checkAllowed(any(), any());
        verify(quotaService, never()).consume(any(), any(), any());
        verify(streamPublisher, never()).publish(any(), any());

        IntelReportDocument completed = sampleReport(List.of("evt_1"));
        when(reportRepository.findByReportIdAndUserId("rpt_abc", "usr_1")).thenReturn(Optional.of(completed));

        assertThatThrownBy(() -> service.updateReport(user, "rpt_abc",
                new UpdateReportRequest("建议买入半导体龙头", null)))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.SAFETY_BLOCKED));

        assertThatThrownBy(() -> service.updateReport(user, "rpt_abc",
                new UpdateReportRequest(null, "强烈推荐买入 600519")))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.SAFETY_BLOCKED));

        verify(reportRepository, never()).save(any());
    }

    @Test
    void retryReportReChecksSnapshotTemplateRadarAndFocusCompliance() {
        Instant now = Instant.now();
        List<IntelReportDocument> blockedCases = List.of(
                reportWithSnapshot("rpt_bad_focus", "合法雷达", "合法模板", List.of("章节A"), "客观中立", "建议买入该股"),
                reportWithSnapshot("rpt_bad_tpl_name", "合法雷达", "台.独模板", List.of("章节A"), "客观中立", null),
                reportWithSnapshot("rpt_bad_section", "合法雷达", "合法模板", List.of("强烈推荐买入清单"), "客观中立", null),
                reportWithSnapshot("rpt_bad_tone", "合法雷达", "合法模板", List.of("章节A"), "输出买卖建议和目标价", null),
                reportWithSnapshot("rpt_bad_radar", "台.独监控雷达", "合法模板", List.of("章节A"), "客观中立", null),
                reportWithSnapshot("rpt_bad_radar_inv", "建议买入跟踪雷达", "合法模板", List.of("章节A"), "客观中立", null)
        );
        for (IntelReportDocument bad : blockedCases) {
            when(reportRepository.findByReportIdAndUserId(bad.reportId(), "usr_1")).thenReturn(Optional.of(bad));
            assertThatThrownBy(() -> service.retryReport(user, bad.reportId()))
                    .isInstanceOf(PulseHubException.class)
                    .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode())
                            .isIn(ErrorCode.CONTENT_MODERATION_BLOCKED, ErrorCode.SAFETY_BLOCKED));
        }
        verify(quotaService, never()).consume(any(), any(), any());
        verify(streamPublisher, never()).publish(any(), any());
        assertThat(now).isNotNull();
    }

    @Test
    void sanitizeReportForReadSanitizesFocusNote() {
        Instant now = Instant.now();
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(sampleCluster("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件")));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed")))
                .thenReturn(List.of(sampleEvent("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件")));

        IntelReportDocument leaderFocus = reportWithSnapshot(
                "rpt_leader", null, null, List.of(), null, "关注习近平总书记主持召开的会议精神");
        when(reportRepository.findByReportIdAndUserId("rpt_leader", "usr_1")).thenReturn(Optional.of(leaderFocus));
        ReportDetailResponse leaderDetail = service.getReportDetail(user, "rpt_leader");
        assertThat(leaderDetail.focusNote()).doesNotContain("习近平");

        IntelReportDocument blockedFocus = reportWithSnapshot(
                "rpt_blocked_focus", null, null, List.of(), null, "涉及台.独相关关注重点");
        when(reportRepository.findByReportIdAndUserId("rpt_blocked_focus", "usr_1")).thenReturn(Optional.of(blockedFocus));
        ReportDetailResponse blockedDetail = service.getReportDetail(user, "rpt_blocked_focus");
        assertThat(blockedDetail.focusNote()).isEqualTo("该关注重点涉及受限内容，已依规遮蔽");
        assertThat(now).isNotNull();
    }

    @Test
    void retryReportRejectsCompletedAndFreshGenerating() {
        Instant now = Instant.now();
        IntelReportDocument completed = sampleReport(List.of("evt_ok"));
        IntelReportDocument freshGenerating = reportWithStatus(
                "rpt_gen", IntelReportDocument.STATUS_GENERATING, now.minus(Duration.ofMinutes(2)), null, null);
        when(reportRepository.findByReportIdAndUserId("rpt_done", "usr_1")).thenReturn(Optional.of(completed));
        when(reportRepository.findByReportIdAndUserId("rpt_gen", "usr_1")).thenReturn(Optional.of(freshGenerating));

        assertThatThrownBy(() -> service.retryReport(user, "rpt_done"))
                .isInstanceOf(PulseHubException.class)
                .hasMessageContaining("不可重试");
        assertThatThrownBy(() -> service.retryReport(user, "rpt_gen"))
                .isInstanceOf(PulseHubException.class)
                .hasMessageContaining("不可重试");

        verify(quotaService, never()).consume(any(), any(), any());
        verify(streamPublisher, never()).publish(any(), any());
    }

    @Test
    void nonCompletedReportsRejectEditExportAndCreateShare() {
        Instant now = Instant.now();
        for (String status : List.of(
                IntelReportDocument.STATUS_QUEUED,
                IntelReportDocument.STATUS_GENERATING,
                IntelReportDocument.STATUS_FAILED)) {
            IntelReportDocument doc = reportWithStatus("rpt_" + status, status, now, null, null);
            when(reportRepository.findByReportIdAndUserId("rpt_" + status, "usr_1")).thenReturn(Optional.of(doc));

            assertThatThrownBy(() -> service.updateReport(user, "rpt_" + status, new UpdateReportRequest("新标题", null)))
                    .isInstanceOf(PulseHubException.class)
                    .hasMessageContaining("仅已生成完成的研报支持该操作");
            assertThatThrownBy(() -> service.exportReportMarkdown(user, "rpt_" + status, "markdown"))
                    .isInstanceOf(PulseHubException.class)
                    .hasMessageContaining("仅已生成完成的研报支持该操作");
            assertThatThrownBy(() -> service.createShare(user, "rpt_" + status, new CreateReportShareRequest(7, null)))
                    .isInstanceOf(PulseHubException.class)
                    .hasMessageContaining("仅已生成完成的研报支持该操作");
        }
        verify(quotaService, never()).consume(eq("usr_1"), any(), eq(QuotaMetric.EXPORTS));
    }

    @Test
    void legacyNullStatusDocumentTreatedAsCompletedAndEmptyQueuedSummaryPreserved() {
        Instant now = Instant.parse("2026-12-23T08:00:00Z");
        IntelReportDocument legacyNullStatus = new IntelReportDocument(
                "m_leg", "rpt_legacy", "usr_1", "ws_1", "历史研报", "weekly_brief", "events", null,
                List.of("evt_ok"), null, "历史摘要", List.of(), List.of(), List.of(), null,
                "deepseek-chat", 100, 100, 200, 0.001, 0.007, now, now, "1.0",
                null, null, null, null, null, false
        );
        IntelReportDocument queuedEmpty = reportWithStatus("rpt_q", IntelReportDocument.STATUS_QUEUED, now, null, null);

        assertThat(legacyNullStatus.effectiveStatus()).isEqualTo(IntelReportDocument.STATUS_COMPLETED);

        when(reportRepository.findByUserIdOrderByUpdatedAtDesc(eq("usr_1"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(legacyNullStatus, queuedEmpty)));
        when(shareRepository.findByReportIdInAndStatus(any(), eq(ReportShareDocument.STATUS_ACTIVE)))
                .thenReturn(List.of());

        ReportListResponse list = service.listReports(user, 1, 20);
        assertThat(list.items()).hasSize(2);
        assertThat(list.items().get(0).status()).isEqualTo("completed");
        assertThat(list.items().get(0).executiveSummary()).isEqualTo("历史摘要");
        assertThat(list.items().get(1).status()).isEqualTo("queued");
        assertThat(list.items().get(1).executiveSummary()).isEmpty();

        when(reportRepository.findByReportIdAndUserId("rpt_legacy", "usr_1")).thenReturn(Optional.of(legacyNullStatus));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(sampleCluster("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件")));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed")))
                .thenReturn(List.of(sampleEvent("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件")));

        ReportDetailResponse detail = service.getReportDetail(user, "rpt_legacy");
        assertThat(detail.status()).isEqualTo("completed");
        String md = service.exportReportMarkdown(user, "rpt_legacy", "markdown");
        assertThat(md).contains("历史研报");
    }

    @Test
    void dynamicFailClosedRedactsNewlyBlockedEventOnReadAndExport() {
        IntelReportDocument stored = sampleReport(List.of("evt_ok", "evt_now_blocked"));
        when(reportRepository.findByReportIdAndUserId("rpt_abc", "usr_1")).thenReturn(Optional.of(stored));

        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(
                sampleCluster("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件"),
                sampleCluster("evt_now_blocked", SafetyStatus.BLOCKED.getValue(), "已下架事件标题")
        ));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(
                sampleEvent("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件")
        ));

        ReportDetailResponse detail = service.getReportDetail(user, "rpt_abc");
        assertThat(detail.redactedEventCount()).isEqualTo(1);
        assertThat(detail.redactedNotice()).contains("1");
        assertThat(detail.citations()).extracting(ReportCitationDto::eventId).containsExactly("evt_ok");
        assertThat(detail.keyTakeaways().get(0).text()).isEqualTo("正常要点");
        assertThat(detail.keyTakeaways().get(1).text()).isEqualTo(IntelReportService.REDACTED_PLACEHOLDER);
        assertThat(detail.keyTakeaways().get(1).citeId()).isNull();
        assertThat(detail.sections().get(0).bulletPoints().get(1).text())
                .isEqualTo(IntelReportService.REDACTED_PLACEHOLDER);

        String markdown = service.exportReportMarkdown(user, "rpt_abc", "markdown");
        verify(quotaService).consume("usr_1", "pro", QuotaMetric.EXPORTS);
        assertThat(markdown).doesNotContain("[A1-S1]");
        assertThat(markdown).doesNotContain("[A2-S1]");
        assertThat(markdown).doesNotContain("违规引文内容");
        assertThat(markdown).contains(IntelReportService.REDACTED_PLACEHOLDER);
        assertThat(markdown).contains("https://example.com/ok");
    }

    @Test
    void stripsFullWidthAndSlashRemovedCitationRefsOnRead() {
        Instant now = Instant.now();
        IntelReportDocument stored = new IntelReportDocument(
                "m_rpt_fw", "rpt_fw", "usr_1", "ws_1", "全角引用遮蔽测试",
                "weekly_brief", "events", null, List.of("evt_ok", "evt_now_blocked"), null,
                "综合观察【A1-S1 / A2-S1】。",
                List.of(new ReportSection(
                        "行业进展",
                        "仅留合规引文【A1-S1、A2-S1】，移除全部受限引文【A2-S1】。",
                        List.of(new ReportBulletPoint("要点文本 [A1-S1 / A2-S1]。", "A1-S1", "evt_ok"))
                )),
                List.of(new ReportBulletPoint("核心要点。", "A1-S1", "evt_ok")),
                List.of(
                        new ReportCitation("A1-S1", "art_1", "evt_ok", "https://example.com/ok", "信源A", "合规报道", "合规摘录"),
                        new ReportCitation("A2-S1", "art_2", "evt_now_blocked", "https://example.com/bad", "信源B", "受限报道", "受限摘录")
                ),
                null, "deepseek-chat", 100, 50, 150, 0.001, 0.007, now, now, "1.0"
        );
        when(reportRepository.findByReportIdAndUserId("rpt_fw", "usr_1")).thenReturn(Optional.of(stored));
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(
                sampleCluster("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件"),
                sampleCluster("evt_now_blocked", SafetyStatus.BLOCKED.getValue(), "已下架事件")
        ));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(
                sampleEvent("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件")
        ));

        ReportDetailResponse detail = service.getReportDetail(user, "rpt_fw");
        assertThat(detail.executiveSummary())
                .isEqualTo("综合观察【A1-S1】。")
                .doesNotContain("A2-S1");
        assertThat(detail.sections().get(0).content())
                .isEqualTo("仅留合规引文【A1-S1】，移除全部受限引文。")
                .doesNotContain("A2-S1");
        assertThat(detail.sections().get(0).bulletPoints().get(0).text())
                .isEqualTo("要点文本 [A1-S1]。")
                .doesNotContain("A2-S1");
    }

    @Test
    void publicShareReturns404WhenAllSourceEventsBecomeBlocked() {
        String token = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        ReportShareDocument share = new ReportShareDocument(
                "s1", "shr_1", "rpt_abc", "usr_1", token.substring(0, 8),
                IntelReportService.sha256Hex(token), false, null,
                ReportShareDocument.STATUS_ACTIVE, Instant.now().plus(Duration.ofDays(7)),
                0L, null, null, Instant.now(), "1.0"
        );
        IntelReportDocument stored = sampleReport(List.of("evt_now_blocked"));
        when(shareRepository.findByTokenHash(IntelReportService.sha256Hex(token))).thenReturn(Optional.of(share));
        when(reportRepository.findByReportId("rpt_abc")).thenReturn(Optional.of(stored));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(sampleCluster("evt_now_blocked", SafetyStatus.BLOCKED.getValue(), "下架事件")));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of());

        assertThatThrownBy(() -> service.getPublicShare(token, "127.0.0.1"))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.EVENT_NOT_FOUND));
    }

    @Test
    void passcodeLockedShareHidesTitleAndVerifiesSaltedSha256Hash() {
        IntelReportDocument stored = sampleReport(List.of("evt_ok"));
        when(reportRepository.findByReportIdAndUserId("rpt_abc", "usr_1")).thenReturn(Optional.of(stored));

        CreateReportShareResponse created = service.createShare(
                user, "rpt_abc", new CreateReportShareRequest(7, "Pulse2026"));
        assertThat(created.shareToken()).hasSize(64);
        assertThat(created.sharePath()).isEqualTo("/share/" + created.shareToken());

        ArgumentCaptor<ReportShareDocument> shareCaptor = ArgumentCaptor.forClass(ReportShareDocument.class);
        verify(shareRepository).save(shareCaptor.capture());
        ReportShareDocument savedShare = shareCaptor.getValue();
        assertThat(savedShare.tokenHash()).isEqualTo(IntelReportService.sha256Hex(created.shareToken()));
        assertThat(savedShare.tokenHash()).isNotEqualTo(created.shareToken());
        assertThat(savedShare.passcodeHash()).contains(":");
        assertThat(savedShare.passcodeHash()).doesNotContain("Pulse2026");

        when(shareRepository.findByTokenHash(savedShare.tokenHash())).thenReturn(Optional.of(savedShare));
        when(reportRepository.findByReportId("rpt_abc")).thenReturn(Optional.of(stored));
        when(eventClusterRepository.findByClusterIdIn(any()))
                .thenReturn(List.of(sampleCluster("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件")));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed")))
                .thenReturn(List.of(sampleEvent("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件")));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(ReportShareDocument.class)))
                .thenReturn(new ReportShareDocument(
                        savedShare.id(), savedShare.shareId(), savedShare.reportId(), savedShare.userId(),
                        savedShare.tokenPrefix(), savedShare.tokenHash(), true, savedShare.passcodeHash(),
                        savedShare.status(), savedShare.expiresAt(), 1L, Instant.now(), null, savedShare.createdAt(), "1.0"
                ));

        PublicShareResponse locked = service.getPublicShare(created.shareToken(), "10.0.0.1");
        assertThat(locked.locked()).isTrue();
        assertThat(locked.passcodeRequired()).isTrue();
        assertThat(locked.title()).isNull();
        assertThat(locked.report()).isNull();

        assertThatThrownBy(() -> service.unlockPublicShare(created.shareToken(), "WrongPass", "10.0.0.1"))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));

        PublicShareResponse unlocked = service.unlockPublicShare(created.shareToken(), "Pulse2026", "10.0.0.1");
        assertThat(unlocked.locked()).isFalse();
        assertThat(unlocked.viewCount()).isEqualTo(1L);
        assertThat(unlocked.report()).isNotNull();
        assertThat(unlocked.report().title()).isEqualTo("半导体行业周报");
    }

    @Test
    void deleteReportCascadeRevokesAllActiveShares() {
        IntelReportDocument stored = sampleReport(List.of("evt_ok"));
        when(reportRepository.findByReportIdAndUserId("rpt_abc", "usr_1")).thenReturn(Optional.of(stored));

        DeleteReportResponse res = service.deleteReport(user, "rpt_abc");
        assertThat(res.deleted()).isTrue();
        assertThat(res.reportId()).isEqualTo("rpt_abc");

        verify(mongoTemplate).updateMulti(any(Query.class), any(Update.class), eq(ReportShareDocument.class));
        verify(reportRepository).delete(stored);
    }

    @Test
    void generateReportWithCustomTemplateSnapshotsMetadataAndFallsBackDefaultFocusNote() throws Exception {
        com.pulsehub.api.repository.ReportTemplateRepository templateRepo =
                mock(com.pulsehub.api.repository.ReportTemplateRepository.class);
        IntelReportService serviceWithTpl = new IntelReportService(
                reportRepository, shareRepository, eventRepository, eventClusterRepository,
                radarRuleRepository, radarDigestService, userRepository, effectivePlanService,
                quotaService, rateLimiter, streamPublisher, objectMapper, markdownBriefRenderer,
                (ComplianceLexiconService) null, mongoTemplate, templateRepo
        );

        EventDocument evt1 = sampleEvent("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        EventClusterDocument cl1 = sampleCluster("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(cl1));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(evt1));
        when(templateRepo.findByTemplateIdAndUserId("tpl_1", "usr_1"))
                .thenReturn(Optional.of(new com.pulsehub.api.domain.ReportTemplateDocument(
                        "mt1", "tpl_1", "usr_1", "ws_1", "我的半导体框架", "说明",
                        List.of("产能跟踪", "交付观察"), "保持客观中立", "默认关注先进封装",
                        Instant.now(), Instant.now(), "1.0"
                )));

        ReportDetailResponse res = serviceWithTpl.generateReport(user, new GenerateReportRequest(
                "custom", "events", List.of("evt_1"), null, "  ", "tpl_1"
        ));

        assertThat(res.templateType()).isEqualTo("custom");
        assertThat(res.customTemplateId()).isEqualTo("tpl_1");
        assertThat(res.templateName()).isEqualTo("我的半导体框架");
        assertThat(res.focusNote()).isEqualTo("默认关注先进封装");
        assertThat(res.triggerType()).isEqualTo("manual");

        ArgumentCaptor<StreamEnvelope> envCaptor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(streamPublisher).publish(eq(StreamTopics.REPORT_REQUESTS), envCaptor.capture());
        JsonNode payload = objectMapper.readTree(envCaptor.getValue().payload());
        assertThat(payload.get("custom_template_id").asText()).isEqualTo("tpl_1");
        assertThat(payload.get("template_name").asText()).isEqualTo("我的半导体框架");
        assertThat(payload.get("custom_sections").get(0).asText()).isEqualTo("产能跟踪");
        assertThat(payload.get("custom_tone").asText()).isEqualTo("保持客观中立");
        assertThat(payload.get("focus_note").asText()).isEqualTo("默认关注先进封装");
    }

    @Test
    void generateReportValidatesPersistsAndForwardsPersonalizationAndUnified400FocusNoteCap() throws Exception {
        EventDocument evt1 = sampleEvent("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        EventClusterDocument cl1 = sampleCluster("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(cl1));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(evt1));

        String focus400 = "重".repeat(400);
        String style200 = "风".repeat(200);
        ReportDetailResponse res = service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_1"), null, focus400,
                null, "ANALYST", "DEEP", style200
        ));

        assertThat(res.writingStyle()).isEqualTo("analyst");
        assertThat(res.lengthTier()).isEqualTo("deep");
        assertThat(res.customStyleNote()).isEqualTo(style200);
        assertThat(res.focusNote()).hasSize(400);

        ArgumentCaptor<IntelReportDocument> docCaptor = ArgumentCaptor.forClass(IntelReportDocument.class);
        verify(reportRepository).save(docCaptor.capture());
        assertThat(docCaptor.getValue().writingStyle()).isEqualTo("analyst");
        assertThat(docCaptor.getValue().lengthTier()).isEqualTo("deep");
        assertThat(docCaptor.getValue().customStyleNote()).isEqualTo(style200);

        ArgumentCaptor<StreamEnvelope> envCaptor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(streamPublisher).publish(eq(StreamTopics.REPORT_REQUESTS), envCaptor.capture());
        JsonNode payload = objectMapper.readTree(envCaptor.getValue().payload());
        assertThat(payload.get("writing_style").asText()).isEqualTo("analyst");
        assertThat(payload.get("length_tier").asText()).isEqualTo("deep");
        assertThat(payload.get("custom_style_note").asText()).isEqualTo(style200);

        // listReports surfaces writing_style & length_tier
        when(reportRepository.findByUserIdOrderByUpdatedAtDesc(eq("usr_1"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(docCaptor.getValue())));
        when(shareRepository.findByReportIdInAndStatus(any(), eq(ReportShareDocument.STATUS_ACTIVE)))
                .thenReturn(List.of());
        ReportListResponse list = service.listReports(user, 1, 20);
        assertThat(list.items().get(0).writingStyle()).isEqualTo("analyst");
        assertThat(list.items().get(0).lengthTier()).isEqualTo("deep");
    }

    @Test
    void generateReportRejectsInvalidPersonalizationAndOverLimitNotesBeforeQuota() {
        EventDocument evt1 = sampleEvent("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        EventClusterDocument cl1 = sampleCluster("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(cl1));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(evt1));

        // focus_note > 400
        assertThatThrownBy(() -> service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_1"), null, "a".repeat(401),
                null, null, null, null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // invalid writing_style
        assertThatThrownBy(() -> service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_1"), null, null,
                null, "poetic", "standard", null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // invalid length_tier
        assertThatThrownBy(() -> service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_1"), null, null,
                null, "executive", "ultra", null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // custom_style_note > 200
        assertThatThrownBy(() -> service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_1"), null, null,
                null, "executive", "standard", "b".repeat(201)
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // custom_style_note sensitive term
        assertThatThrownBy(() -> service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_1"), null, null,
                null, "executive", "standard", "使用台.独视角撰写"
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        // custom_style_note investment advice
        assertThatThrownBy(() -> service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_1"), null, null,
                null, "executive", "standard", "末尾给出建议买入标的与目标价"
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SAFETY_BLOCKED);

        verify(rateLimiter, never()).checkAllowed(any(), any());
        verify(quotaService, never()).consume(any(), any(), any());
        verify(streamPublisher, never()).publish(any(), any());
    }

    @Test
    void retryReportChecksAndPreservesPersonalizationSnapshotAndReadSanitizesCustomStyleNote() throws Exception {
        EventDocument evt1 = sampleEvent("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件");
        EventClusterDocument cl1 = sampleCluster("evt_ok", SafetyStatus.PASSED.getValue(), "正常事件");
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(cl1));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(evt1));

        Instant now = Instant.now();
        // Unsafe custom_style_note rejected on retry
        IntelReportDocument badStyleSensitive = new IntelReportDocument(
                "m1", "rpt_cs_bad1", "usr_1", "ws_1", "研报", "weekly_brief", "events", null,
                List.of("evt_ok"), null, "", List.of(), List.of(), List.of(), null,
                "", 0, 0, 0, 0.0, 0.0, now, now, "1.0",
                IntelReportDocument.STATUS_FAILED, "ERR", "err", null, "2026-12-23", false,
                null, null, List.of(), null, IntelReportDocument.TRIGGER_MANUAL, false, null,
                "gen_111111111111", null, "newsletter", "concise", "台.独口径"
        );
        IntelReportDocument badStyleAdvice = new IntelReportDocument(
                "m2", "rpt_cs_bad2", "usr_1", "ws_1", "研报", "weekly_brief", "events", null,
                List.of("evt_ok"), null, "", List.of(), List.of(), List.of(), null,
                "", 0, 0, 0, 0.0, 0.0, now, now, "1.0",
                IntelReportDocument.STATUS_FAILED, "ERR", "err", null, "2026-12-23", false,
                null, null, List.of(), null, IntelReportDocument.TRIGGER_MANUAL, false, null,
                "gen_111111111112", null, "newsletter", "concise", "输出强烈推荐买入清单"
        );
        when(reportRepository.findByReportIdAndUserId("rpt_cs_bad1", "usr_1"))
                .thenReturn(Optional.of(badStyleSensitive));
        when(reportRepository.findByReportIdAndUserId("rpt_cs_bad2", "usr_1"))
                .thenReturn(Optional.of(badStyleAdvice));
        assertThatThrownBy(() -> service.retryReport(user, "rpt_cs_bad1"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);
        assertThatThrownBy(() -> service.retryReport(user, "rpt_cs_bad2"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SAFETY_BLOCKED);
        verify(quotaService, never()).consume(any(), any(), any());

        // Valid personalization preserved on retry
        IntelReportDocument validFailed = new IntelReportDocument(
                "m3", "rpt_cs_ok", "usr_1", "ws_1", "研报", "weekly_brief", "events", null,
                List.of("evt_ok"), "关注交付", "", List.of(), List.of(), List.of(), null,
                "", 0, 0, 0, 0.0, 0.0, now, now, "1.0",
                IntelReportDocument.STATUS_FAILED, "ERR", "err", null, "2026-12-23", false,
                null, null, List.of(), null, IntelReportDocument.TRIGGER_MANUAL, false, null,
                "gen_111111111113", null, "newsletter", "concise", "语气简洁、多用短句"
        );
        when(reportRepository.findByReportIdAndUserId("rpt_cs_ok", "usr_1"))
                .thenReturn(Optional.of(validFailed));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(IntelReportDocument.class)))
                .thenReturn(new IntelReportDocument(
                        "m3", "rpt_cs_ok", "usr_1", "ws_1", "研报", "weekly_brief", "events", null,
                        List.of("evt_ok"), "关注交付", "", List.of(), List.of(), List.of(), null,
                        "", 0, 0, 0, 0.0, 0.0, now, now, "1.0",
                        IntelReportDocument.STATUS_QUEUED, null, null, null, "2026-12-23", false,
                        null, null, List.of(), null, IntelReportDocument.TRIGGER_MANUAL, false, null,
                        "gen_222222222222", null, "newsletter", "concise", "语气简洁、多用短句"
                ));

        ReportDetailResponse retried = service.retryReport(user, "rpt_cs_ok");
        assertThat(retried.writingStyle()).isEqualTo("newsletter");
        assertThat(retried.lengthTier()).isEqualTo("concise");
        assertThat(retried.customStyleNote()).isEqualTo("语气简洁、多用短句");

        ArgumentCaptor<StreamEnvelope> envCaptor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(streamPublisher).publish(eq(StreamTopics.REPORT_REQUESTS), envCaptor.capture());
        JsonNode retryPayload = objectMapper.readTree(envCaptor.getValue().payload());
        assertThat(retryPayload.get("writing_style").asText()).isEqualTo("newsletter");
        assertThat(retryPayload.get("length_tier").asText()).isEqualTo("concise");
        assertThat(retryPayload.get("custom_style_note").asText()).isEqualTo("语气简洁、多用短句");

        // sanitizeReportForRead sanitizes leader names and hard-blocks restricted custom_style_note
        IntelReportDocument leaderStyle = new IntelReportDocument(
                "m4", "rpt_cs_leader", "usr_1", "ws_1", "研报", "weekly_brief", "events", null,
                List.of("evt_ok"), null, "", List.of(), List.of(), List.of(), null,
                "", 0, 0, 0, 0.0, 0.0, now, now, "1.0",
                IntelReportDocument.STATUS_COMPLETED, null, null, null, "2026-12-23", false,
                null, null, List.of(), null, IntelReportDocument.TRIGGER_MANUAL, false, null,
                "gen_333333333333", null, "plain", "standard", "围绕习近平总书记讲话口吻整理"
        );
        when(reportRepository.findByReportIdAndUserId("rpt_cs_leader", "usr_1"))
                .thenReturn(Optional.of(leaderStyle));
        assertThat(service.getReportDetail(user, "rpt_cs_leader").customStyleNote())
                .doesNotContain("习近平");

        when(reportRepository.findByReportIdAndUserId("rpt_cs_bad1", "usr_1"))
                .thenReturn(Optional.of(badStyleSensitive));
        assertThat(service.getReportDetail(user, "rpt_cs_bad1").customStyleNote())
                .isEqualTo("该自定义写作风格涉及受限内容，已依规遮蔽");
    }

    private static IntelReportDocument sampleReport(List<String> eventIds) {
        return new IntelReportDocument(
                "m_rpt",
                "rpt_abc",
                "usr_1",
                "ws_1",
                "半导体行业周报",
                "weekly_brief",
                "events",
                null,
                eventIds,
                null,
                "摘要内容 [A1-S1] [A2-S1]",
                List.of(new ReportSection(
                        "行业进展",
                        "正文描述 [A1-S1] 与 [A2-S1]",
                        List.of(
                                new ReportBulletPoint("正常要点", "A1-S1", "evt_ok"),
                                new ReportBulletPoint("违规事件关联要点", "A2-S1", "evt_now_blocked")
                        )
                )),
                List.of(
                        new ReportBulletPoint("正常要点", "A1-S1", "evt_ok"),
                        new ReportBulletPoint("涉违规要点", "A2-S1", "evt_now_blocked")
                ),
                List.of(
                        new ReportCitation("A1-S1", "art_1", "evt_ok", "https://example.com/ok", "信源A", "正常标题", "正常引文内容"),
                        new ReportCitation("A2-S1", "art_2", "evt_now_blocked", "https://example.com/bad", "信源B", "涉违规标题", "违规引文内容")
                ),
                "关注 Q1 订单",
                "deepseek-chat",
                1000,
                500,
                1500,
                0.0008,
                0.0058,
                Instant.parse("2026-12-23T08:00:00Z"),
                Instant.parse("2026-12-23T08:00:00Z"),
                "1.0"
        );
    }

    private static IntelReportDocument reportWithStatus(
            String reportId,
            String status,
            Instant updatedAt,
            String errorCode,
            String errorMessage
    ) {
        return reportWithStatus(reportId, status, updatedAt, errorCode, errorMessage, null, null);
    }

    private static IntelReportDocument reportWithStatus(
            String reportId,
            String status,
            Instant updatedAt,
            String errorCode,
            String errorMessage,
            String generationId,
            Instant leaseExpiresAt
    ) {
        return new IntelReportDocument(
                "m_" + reportId,
                reportId,
                "usr_1",
                "ws_1",
                "行业周报（生成中…）",
                "weekly_brief",
                "events",
                null,
                List.of("evt_ok"),
                null,
                "",
                List.of(),
                List.of(),
                List.of(),
                null,
                "",
                0,
                0,
                0,
                0.0,
                0.0,
                updatedAt,
                updatedAt,
                "1.0",
                status,
                errorCode,
                errorMessage,
                null,
                "2026-12-23",
                false,
                null,
                null,
                List.of(),
                null,
                IntelReportDocument.TRIGGER_MANUAL,
                false,
                null,
                generationId,
                leaseExpiresAt
        );
    }

    private static IntelReportDocument reportWithSnapshot(
            String reportId,
            String radarName,
            String templateName,
            List<String> customSections,
            String customTone,
            String focusNote
    ) {
        Instant now = Instant.now();
        return new IntelReportDocument(
                "m_" + reportId,
                reportId,
                "usr_1",
                "ws_1",
                "行业周报",
                "custom",
                "radar",
                radarName != null ? "rad_1" : null,
                List.of("evt_ok"),
                focusNote,
                "",
                List.of(),
                List.of(),
                List.of(),
                null,
                "",
                0,
                0,
                0,
                0.0,
                0.0,
                now,
                now,
                "1.0",
                IntelReportDocument.STATUS_FAILED,
                "ERR",
                "failed",
                radarName,
                "2026-12-23",
                false,
                "tpl_1",
                templateName,
                customSections,
                customTone,
                IntelReportDocument.TRIGGER_MANUAL,
                false,
                null,
                "gen_aaaaaaaaaaaa",
                null
        );
    }

    private static EventDocument sampleEvent(String eventId, String safetyStatus, String title) {
        return new EventDocument(
                "m_" + eventId, eventId, eventId, "ai_tech", title, "导语", null,
                List.of(), List.of(), List.of(), List.of(), List.of("信源A"),
                2, 2, safetyStatus, true, 88.0,
                Instant.now(), Instant.now(), "1.0"
        );
    }

    private static EventClusterDocument sampleCluster(String clusterId, String safetyStatus, String title) {
        return new EventClusterDocument(
                "mc_" + clusterId, clusterId, "ai_tech", title, null,
                2, 2, List.of("s1"), List.of("信源A"), List.of("a1"), List.of(),
                88.0, safetyStatus, null, "ready",
                Instant.now(), Instant.now(), Instant.now(), "1.0"
        );
    }
}
