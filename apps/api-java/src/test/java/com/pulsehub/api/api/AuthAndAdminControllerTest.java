package com.pulsehub.api.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.AdminAiBillingPeriodSummaryDto;
import com.pulsehub.api.api.dto.AdminAiBillingResponse;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigPayload;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigUpdateRequest;
import com.pulsehub.api.api.dto.AdminAiBudgetPayload;
import com.pulsehub.api.api.dto.AdminAiDailyBillingItemDto;
import com.pulsehub.api.api.dto.AdminAiEmergencyStopRequest;
import com.pulsehub.api.api.dto.AdminAiOperationBreakdownDto;
import com.pulsehub.api.api.dto.AdminDlqItem;
import com.pulsehub.api.api.dto.AdminDlqListPayload;
import com.pulsehub.api.api.dto.AdminDlqReplayPayload;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminOverviewResponse;
import com.pulsehub.api.api.dto.AdminPipelineRunItem;
import com.pulsehub.api.api.dto.AdminSafetyStatsPayload;
import com.pulsehub.api.api.dto.AdminSourceItem;
import com.pulsehub.api.api.dto.AdminSourceRunStat;
import com.pulsehub.api.api.dto.AuthConfigResponse;
import com.pulsehub.api.api.dto.AuthMeResponse;
import com.pulsehub.api.api.dto.AuthTokenResponse;
import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.KeyMetricDto;
import com.pulsehub.api.api.dto.LogoutResponse;
import com.pulsehub.api.api.dto.QuotaItemResponse;
import com.pulsehub.api.api.dto.ResetPasswordResponse;
import com.pulsehub.api.api.dto.RssTokenResponse;
import com.pulsehub.api.api.dto.SendEmailCodeResponse;
import com.pulsehub.api.api.dto.SourceMosaicDto;
import com.pulsehub.api.api.dto.TimelineNodeDto;
import com.pulsehub.api.api.dto.UserProfileResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.security.AuthInterceptor;
import com.pulsehub.api.security.AuthSessionService;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.service.AdminAiBillingService;
import com.pulsehub.api.service.AdminOpsService;
import com.pulsehub.api.service.AdminOverviewService;
import com.pulsehub.api.service.AuthService;
import com.pulsehub.api.service.EventQueryService;
import com.pulsehub.api.service.EventSummaryCommandService;
import com.pulsehub.api.service.MarkdownBriefRenderer;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {AuthController.class, AdminController.class, EventController.class})
@Import({
        GlobalExceptionHandler.class,
        WebConfig.class,
        AuthInterceptor.class,
        JwtTokenProvider.class,
        MarkdownBriefRenderer.class
})
class AuthAndAdminControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private AuthSessionService authSessionService;

    @MockitoBean
    private AdminOverviewService adminOverviewService;

    @MockitoBean
    private AdminOpsService adminOpsService;

    @MockitoBean
    private AdminAiBillingService adminAiBillingService;

    @MockitoBean
    private EventQueryService eventQueryService;

    @MockitoBean
    private EventSummaryCommandService summaryCommandService;

    @MockitoBean
    private QuotaService quotaService;

    @MockitoBean
    private SlidingWindowRateLimiter rateLimiter;

    @BeforeEach
    void setUpSessionMock() {
        when(authSessionService.isSessionValid(any())).thenReturn(true);
    }

    @Test
    void registerAndLoginReturn201And200WithSnakeCasePayload() throws Exception {
        UserProfileResponse profile = new UserProfileResponse(
                "usr_001", "alice@example.com", "Alice", "user", "beta_free", List.of(), true, Instant.parse("2026-11-25T10:00:00Z")
        );
        AuthTokenResponse tokenResponse = new AuthTokenResponse("jwt-token", "Bearer", 86400L, profile);
        when(authService.register(any(), any())).thenReturn(tokenResponse);
        when(authService.login(any(), any())).thenReturn(tokenResponse);

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"alice@example.com","password":"Password123!","display_name":"Alice","email_code":"123456"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.access_token").value("jwt-token"))
                .andExpect(jsonPath("$.data.user.plan_tier").value("beta_free"))
                .andExpect(jsonPath("$.data.user.email_verified").value(true));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"alice@example.com","password":"Password123!"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user.email").value("alice@example.com"));
    }

    @Test
    void protectedEndpointsEnforce401And403Rbac() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        mockMvc.perform(get("/api/v1/admin/overview")
                        .header("Authorization", "Bearer invalid.jwt.token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        String userToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_001", "alice@example.com", "user", "beta_free")
        );
        mockMvc.perform(get("/api/v1/admin/overview")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        String adminToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro")
        );
        when(adminOverviewService.getOverview()).thenReturn(
                new AdminOverviewResponse(12, 8, 45, 20, 3, 1.25, 5.0, false, 26, 1, 2, 1)
        );
        mockMvc.perform(get("/api/v1/admin/overview")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.users_total").value(12))
                .andExpect(jsonPath("$.data.blocked_clusters_total").value(3))
                .andExpect(jsonPath("$.data.ai_budget_used_usd").value(1.25))
                .andExpect(jsonPath("$.data.ai_budget_limit_usd").value(5.0))
                .andExpect(jsonPath("$.data.ai_circuit_open").value(false))
                .andExpect(jsonPath("$.data.sources_enabled_total").value(26))
                .andExpect(jsonPath("$.data.sources_open_circuit_total").value(1))
                .andExpect(jsonPath("$.data.dlq_count").value(2))
                .andExpect(jsonPath("$.data.recent_runs_failed_24h").value(1));
    }

    @Test
    void allSlice4AdminEndpointsEnforce401And403Rbac() throws Exception {
        String userToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_001", "alice@example.com", "user", "beta_free")
        );

        var requests = List.of(
                get("/api/v1/admin/overview"),
                get("/api/v1/admin/sources"),
                patch("/api/v1/admin/sources/ithome")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"),
                post("/api/v1/admin/sources/ithome/reset-circuit"),
                get("/api/v1/admin/pipeline-runs"),
                post("/api/v1/admin/ops/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source_id\":\"ithome\"}"),
                get("/api/v1/admin/safety-stats"),
                get("/api/v1/admin/dlq"),
                post("/api/v1/admin/dlq/1732548000-0/replay"),
                post("/api/v1/admin/ai-budget/reset-circuit"),
                get("/api/v1/admin/ai-budget/billing?days=7"),
                put("/api/v1/admin/ai-budget/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"daily_budget_usd\":10.0,\"daily_token_limit\":3000000,\"prompt_usd_per_1m\":0.27,\"completion_usd_per_1m\":1.10,\"usd_to_cny_rate\":7.2}"),
                post("/api/v1/admin/ai-budget/emergency-stop")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"reason\":\"maintenance\"}")
        );

        for (var builder : requests) {
            mockMvc.perform(builder)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(40101));
        }

        var userRequests = List.of(
                get("/api/v1/admin/overview").header("Authorization", "Bearer " + userToken),
                get("/api/v1/admin/sources").header("Authorization", "Bearer " + userToken),
                patch("/api/v1/admin/sources/ithome")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"),
                post("/api/v1/admin/sources/ithome/reset-circuit").header("Authorization", "Bearer " + userToken),
                get("/api/v1/admin/pipeline-runs").header("Authorization", "Bearer " + userToken),
                post("/api/v1/admin/ops/crawl")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source_id\":\"ithome\"}"),
                get("/api/v1/admin/safety-stats").header("Authorization", "Bearer " + userToken),
                get("/api/v1/admin/dlq").header("Authorization", "Bearer " + userToken),
                post("/api/v1/admin/dlq/1732548000-0/replay").header("Authorization", "Bearer " + userToken),
                post("/api/v1/admin/ai-budget/reset-circuit").header("Authorization", "Bearer " + userToken),
                get("/api/v1/admin/ai-budget/billing?days=7").header("Authorization", "Bearer " + userToken),
                put("/api/v1/admin/ai-budget/config")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"daily_budget_usd\":10.0,\"daily_token_limit\":3000000,\"prompt_usd_per_1m\":0.27,\"completion_usd_per_1m\":1.10,\"usd_to_cny_rate\":7.2}"),
                post("/api/v1/admin/ai-budget/emergency-stop")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"reason\":\"maintenance\"}")
        );

        for (var builder : userRequests) {
            mockMvc.perform(builder)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(40301));
        }
    }

    @Test
    void adminOpsEndpointsReturnExpectedSnakeCasePayloadsForAdmin() throws Exception {
        String adminToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro")
        );

        AdminSourceItem sourceItem = new AdminSourceItem(
                "ithome", "IT之家", "domestic", "rss", "ai_tech",
                false, 30, true, "closed", 0, null, Instant.parse("2026-11-25T15:00:00Z"), null
        );
        when(adminOpsService.listSources()).thenReturn(List.of(sourceItem));
        when(adminOpsService.updateSourceEnabled("ithome", false)).thenReturn(
                new AdminSourceItem(
                        "ithome", "IT之家", "domestic", "rss", "ai_tech",
                        false, 30, false, "closed", 0, null, null, null
                )
        );
        when(adminOpsService.resetSourceCircuit("ithome", "usr_admin")).thenReturn(
                new AdminOpsCommandPayload("cmd_reset_1", "source.reset_circuit", "ithome", true)
        );
        when(adminOpsService.listPipelineRuns(20)).thenReturn(List.of(
                new AdminPipelineRunItem(
                        "run_1", "manual", "tr_1", Instant.parse("2026-11-25T14:00:00Z"),
                        Instant.parse("2026-11-25T14:01:00Z"), "succeeded", 30, 10, 4, 3, 1, 2, null,
                        List.of(new AdminSourceRunStat("ithome", 10, 4, "ok", null, 250))
                )
        ));
        when(adminOpsService.triggerCrawl("ithome", "usr_admin")).thenReturn(
                new AdminOpsCommandPayload("cmd_crawl_1", "crawl.trigger", "ithome", true)
        );
        when(adminOpsService.getSafetyStats(7)).thenReturn(
                new AdminSafetyStatsPayload(
                        7, 25, 3, 1,
                        List.of(new AdminSafetyStatsPayload.ReasonCount("investment_advice", 3)),
                        List.of(new AdminSafetyStatsPayload.DailyBucket("2026-11-25", 25, 3))
                )
        );
        when(adminOpsService.listDlq(30)).thenReturn(
                new AdminDlqListPayload(1L, List.of(
                        new AdminDlqItem("1732548000-0", "pulse:ops_commands", "1732547999-0", "boom", 3,
                                "2026-11-25T14:30:00Z", "tr_dlq")
                ))
        );
        when(adminOpsService.replayDlqEntry("1732548000-0")).thenReturn(
                new AdminDlqReplayPayload("1732548000-0", "pulse:ops_commands", "1732548100-0", true)
        );
        when(adminOpsService.resetAiBudgetCircuit()).thenReturn(
                new AdminAiBudgetPayload("2026-11-25", false, 3.5, 5.0)
        );

        mockMvc.perform(get("/api/v1/admin/sources").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].source_id").value("ithome"));

        mockMvc.perform(patch("/api/v1/admin/sources/ithome")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false));

        mockMvc.perform(post("/api/v1/admin/sources/ithome/reset-circuit")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.event_type").value("source.reset_circuit"))
                .andExpect(jsonPath("$.data.accepted").value(true));

        mockMvc.perform(get("/api/v1/admin/pipeline-runs").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].run_id").value("run_1"))
                .andExpect(jsonPath("$.data[0].sources_stats[0].source_id").value("ithome"));

        mockMvc.perform(post("/api/v1/admin/ops/crawl")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source_id\":\"ithome\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.command_id").value("cmd_crawl_1"))
                .andExpect(jsonPath("$.data.event_type").value("crawl.trigger"));

        mockMvc.perform(get("/api/v1/admin/safety-stats").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total_passed").value(25))
                .andExpect(jsonPath("$.data.total_blocked").value(3))
                .andExpect(content().string(not(containsString("representative_title"))));

        mockMvc.perform(get("/api/v1/admin/dlq").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total_count").value(1))
                .andExpect(jsonPath("$.data.items[0].entry_id").value("1732548000-0"));

        mockMvc.perform(post("/api/v1/admin/dlq/1732548000-0/replay")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.replayed").value(true))
                .andExpect(jsonPath("$.data.replayed_entry_id").value("1732548100-0"));

        mockMvc.perform(post("/api/v1/admin/ai-budget/reset-circuit")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.circuit_open").value(false));

        AdminAiBudgetConfigPayload cfg = new AdminAiBudgetConfigPayload(
                12.0, 3_500_000L, 0.27, 1.10, 7.20, false, null, "admin@pulsehub.local",
                Instant.parse("2026-11-27T12:00:00Z")
        );
        List<AdminAiOperationBreakdownDto> breakdown = List.of(
                new AdminAiOperationBreakdownDto("stage1_screen", "Stage-1 合规审校", 10L, 1000L, 500L, 1500L, 0.0008, 0.0058, 100.0)
        );
        AdminAiDailyBillingItemDto todayItem = new AdminAiDailyBillingItemDto(
                "2026-11-27", 10L, 1000L, 500L, 1500L, 0.0008, 0.0058, 12.0, 3_500_000L, false, false, 0L, breakdown
        );
        when(adminAiBillingService.getBilling(7)).thenReturn(new AdminAiBillingResponse(
                cfg,
                todayItem,
                7,
                new AdminAiBillingPeriodSummaryDto(10L, 1000L, 500L, 1500L, 0.0008, 0.0058, 0L, breakdown),
                List.of(todayItem)
        ));
        when(adminAiBillingService.updateConfig(any(), any(AdminAiBudgetConfigUpdateRequest.class))).thenReturn(cfg);
        when(adminAiBillingService.setEmergencyStop(any(), any(AdminAiEmergencyStopRequest.class))).thenReturn(
                new AdminAiBudgetConfigPayload(
                        12.0, 3_500_000L, 0.27, 1.10, 7.20, true, "cost audit", "admin@pulsehub.local",
                        Instant.parse("2026-11-27T12:05:00Z")
                )
        );

        mockMvc.perform(get("/api/v1/admin/ai-budget/billing?days=7")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.period_days").value(7))
                .andExpect(jsonPath("$.data.config.daily_budget_usd").value(12.0))
                .andExpect(jsonPath("$.data.today.breakdown[0].operation").value("stage1_screen"))
                .andExpect(jsonPath("$.data.period_summary.total_tokens").value(1500));

        mockMvc.perform(put("/api/v1/admin/ai-budget/config")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"daily_budget_usd\":12.0,\"daily_token_limit\":3500000,\"prompt_usd_per_1m\":0.27,\"completion_usd_per_1m\":1.10,\"usd_to_cny_rate\":7.20}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.daily_token_limit").value(3500000));

        mockMvc.perform(post("/api/v1/admin/ai-budget/emergency-stop")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"reason\":\"cost audit\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emergency_stop").value(true))
                .andExpect(jsonPath("$.data.emergency_stop_reason").value("cost audit"));
    }

    @Test
    void authMeAndRotateRssWorkWithValidBearerToken() throws Exception {
        AuthenticatedUser principal = new AuthenticatedUser("usr_001", "alice@example.com", "user", "beta_free");
        String userToken = jwtTokenProvider.issueToken(principal);

        UserProfileResponse profile = new UserProfileResponse(
                "usr_001", "alice@example.com", "Alice", "user", "beta_free", List.of(), Instant.now()
        );
        when(authService.getCurrentUser(any())).thenReturn(new AuthMeResponse(
                profile,
                List.of(new QuotaItemResponse("radar_matches", 2, 100, "2026-11-25")),
                3,
                1,
                10,
                "http://127.0.0.1:8080/api/v1/rss/tok_abc.xml"
        ));
        when(authService.rotateRssToken("usr_001")).thenReturn(
                new RssTokenResponse("tok_new", "http://127.0.0.1:8080/api/v1/rss/tok_new.xml")
        );

        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unread_count").value(3))
                .andExpect(jsonPath("$.data.radar_limit").value(10))
                .andExpect(jsonPath("$.data.rss_url").value("http://127.0.0.1:8080/api/v1/rss/tok_abc.xml"));

        mockMvc.perform(post("/api/v1/auth/rss-token/rotate")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rss_token").value("tok_new"));
    }

    @Test
    void exportMarkdownUsesQuotaWhenAuthenticatedAndRateLimitWhenAnonymous() throws Exception {
        EventDetailResponse detail = new EventDetailResponse(
                "evt_001", "evt_001", "ai_tech", "测试标题", "导语", null, "ready",
                2, 2, List.of("IT之家"), 80.0,
                List.of(new KeyMetricDto("指标", "10", null, "A1-S1")),
                List.of(new SourceMosaicDto("ithome", "IT之家", "角度", "A1-S1")),
                List.of(new TimelineNodeDto(Instant.now(), "首发", "事实", "A1-S1")),
                List.of(new CitationDto("A1-S1", "art_1", "https://example.com", "IT之家", "原文", "引文")),
                Instant.now(), Instant.now()
        );
        when(eventQueryService.getEventDetail("evt_001")).thenReturn(detail);

        String userToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_001", "alice@example.com", "user", "beta_free")
        );

        mockMvc.perform(get("/api/v1/events/evt_001/export.md")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("# 测试标题")));
        verify(quotaService).consume("usr_001", "beta_free", QuotaMetric.EXPORTS);

        mockMvc.perform(get("/api/v1/events/evt_001/export.md")
                        .header("X-Forwarded-For", "203.0.113.10"))
                .andExpect(status().isOk());
        verify(rateLimiter).checkAllowed(eq(RateLimitPolicies.ANONYMOUS_EXPORT), eq("203.0.113.10"));
    }

    @Test
    void slice7AuthHardeningEndpointsValidateAndReturnSnakeCaseResponses() throws Exception {
        when(authService.getAuthConfig()).thenReturn(
                new AuthConfigResponse(false, "", true, 60, 600)
        );
        mockMvc.perform(get("/api/v1/auth/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.turnstile_enabled").value(false))
                .andExpect(jsonPath("$.data.dev_code_preview_enabled").value(true))
                .andExpect(jsonPath("$.data.otp_cooldown_seconds").value(60))
                .andExpect(jsonPath("$.data.otp_ttl_seconds").value(600));

        when(authService.sendEmailCode(any(), any())).thenReturn(
                new SendEmailCodeResponse(true, "register", 60, 600, "dev_log", "654321")
        );
        mockMvc.perform(post("/api/v1/auth/email-code/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\",\"purpose\":\"register\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sent").value(true))
                .andExpect(jsonPath("$.data.delivery_mode").value("dev_log"))
                .andExpect(jsonPath("$.data.dev_preview_code").value("654321"));

        // Invalid purpose fails bean validation -> 400 / 40001
        mockMvc.perform(post("/api/v1/auth/email-code/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\",\"purpose\":\"unknown\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // Register missing email_code fails bean validation -> 400 / 40001
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\",\"password\":\"Password123!\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        when(authService.resetPassword(any(), any())).thenReturn(new ResetPasswordResponse(true));
        mockMvc.perform(post("/api/v1/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\",\"email_code\":\"654321\",\"new_password\":\"NewPass123!\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reset").value(true));

        String userToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_001", "alice@example.com", "user", "beta_free")
        );

        // Wrong current password returns 400 / 40001 (never 40101)
        when(authService.changePassword(any(), any()))
                .thenThrow(new PulseHubException(ErrorCode.BAD_REQUEST, "current password is incorrect"));
        mockMvc.perform(post("/api/v1/auth/password/change")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current_password\":\"WrongPass!\",\"new_password\":\"NewPass123!\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // Logout with empty body (single device) and all_devices=true
        when(authService.logout(any(), eq(null))).thenReturn(new LogoutResponse(true, false));
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.logged_out").value(true))
                .andExpect(jsonPath("$.data.all_devices").value(false));

        when(authService.logout(any(), any())).thenReturn(new LogoutResponse(true, true));
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"all_devices\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.logged_out").value(true))
                .andExpect(jsonPath("$.data.all_devices").value(true));

        // Profile display_name update
        when(authService.updateProfile(any(), any())).thenReturn(
                new UserProfileResponse(
                        "usr_001", "alice@example.com", "Alice Pro", "user", "beta_free", List.of(), true, Instant.now()
                )
        );
        mockMvc.perform(patch("/api/v1/auth/profile")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"display_name\":\"Alice Pro\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.display_name").value("Alice Pro"))
                .andExpect(jsonPath("$.data.email_verified").value(true));
    }

    @Test
    void authInterceptorRejectsRevokedSessionWith40101() throws Exception {
        String revokedToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_001", "alice@example.com", "user", "beta_free")
        );
        when(authSessionService.isSessionValid(any())).thenReturn(false);

        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + revokedToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }
}
