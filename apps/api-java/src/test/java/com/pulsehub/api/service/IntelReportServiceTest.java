package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.IntelReportDtos.CreateReportShareRequest;
import com.pulsehub.api.api.dto.IntelReportDtos.CreateReportShareResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.DeleteReportResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.GenerateReportRequest;
import com.pulsehub.api.api.dto.IntelReportDtos.PublicShareResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportBulletPointDto;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportCitationDto;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportDetailResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportSectionDto;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.IntelReportDocument;
import com.pulsehub.api.domain.IntelReportDocument.ReportBulletPoint;
import com.pulsehub.api.domain.IntelReportDocument.ReportCitation;
import com.pulsehub.api.domain.IntelReportDocument.ReportSection;
import com.pulsehub.api.domain.ReportShareDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.AiRpcClient.IntelReportRpcData;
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
    private AiRpcClient aiRpcClient;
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
        aiRpcClient = mock(AiRpcClient.class);
        markdownBriefRenderer = new MarkdownBriefRenderer();
        mongoTemplate = mock(MongoTemplate.class);

        when(effectivePlanService.resolvePlanTier("usr_1", "pro")).thenReturn("pro");
        when(userRepository.findByUserId("usr_1")).thenReturn(Optional.of(new UserDocument(
                "m1", "usr_1", "ws_1", "alice@pulsehub.local", "Alice", "hash",
                "user", "pro", List.of(), null, "active", Instant.now(), Instant.now(), "1.0"
        )));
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
                aiRpcClient,
                markdownBriefRenderer,
                (ComplianceLexiconService) null,
                mongoTemplate
        );
    }

    @Test
    void generateReportPersistsRealTokenAndCostMetrics() {
        EventDocument evt1 = sampleEvent("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        EventClusterDocument cl1 = sampleCluster("evt_1", SafetyStatus.PASSED.getValue(), "芯片供应链动态");
        when(eventClusterRepository.findByClusterIdIn(any())).thenReturn(List.of(cl1));
        when(eventRepository.findByEventIdInAndSafetyStatus(any(), eq("passed"))).thenReturn(List.of(evt1));

        when(aiRpcClient.requestIntelReport(any())).thenReturn(new IntelReportRpcData(
                "本周半导体产业链研报",
                "总结多源半导体产能变化。",
                List.of(new ReportSectionDto(
                        "核心动态",
                        "晶圆厂扩产节奏趋于稳定 [A1-S1]。",
                        List.of(new ReportBulletPointDto("产能利用率回升", "A1-S1", "evt_1"))
                )),
                List.of(new ReportBulletPointDto("关注设备端交付周期", "A1-S1", "evt_1")),
                List.of(new ReportCitationDto(
                        "A1-S1", "art_1", "evt_1", "https://example.com/1", "权威科技媒体", "芯片动态", "产能利用率回升至85%。"
                )),
                List.of("evt_1"),
                "deepseek-chat",
                1200,
                800,
                2000,
                0.001204,
                0.008669
        ));

        ReportDetailResponse res = service.generateReport(user, new GenerateReportRequest(
                "weekly_brief", "events", List.of("evt_1"), null, "重点关注设备交付"
        ));

        verify(rateLimiter).checkAllowed(RateLimitPolicies.REPORT_GENERATE, "usr_1");
        verify(quotaService).consume("usr_1", "pro", QuotaMetric.RADAR_DIGESTS);

        ArgumentCaptor<IntelReportDocument> captor = ArgumentCaptor.forClass(IntelReportDocument.class);
        verify(reportRepository).save(captor.capture());
        IntelReportDocument saved = captor.getValue();
        assertThat(saved.reportId()).startsWith("rpt_");
        assertThat(saved.model()).isEqualTo("deepseek-chat");
        assertThat(saved.promptTokens()).isEqualTo(1200);
        assertThat(saved.completionTokens()).isEqualTo(800);
        assertThat(saved.totalTokens()).isEqualTo(2000);
        assertThat(saved.costUsd()).isEqualTo(0.001204);
        assertThat(saved.costCny()).isEqualTo(0.008669);

        assertThat(res.redactedEventCount()).isZero();
        assertThat(res.redactedNotice()).isNull();
        assertThat(res.citations()).hasSize(1);
    }

    @Test
    void generateReportRejectsBlockedEventsBeforeQuotaOrRpc() {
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
        verify(aiRpcClient, never()).requestIntelReport(any());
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
