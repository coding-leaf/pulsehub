package com.pulsehub.api.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
import com.pulsehub.api.api.dto.AdminAuditLogItem;
import com.pulsehub.api.api.dto.AdminAuditLogPageResponse;
import com.pulsehub.api.api.dto.AdminChannelItem;
import com.pulsehub.api.api.dto.AdminDlqBatchDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqBatchReplayPayload;
import com.pulsehub.api.api.dto.AdminDlqDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqItem;
import com.pulsehub.api.api.dto.AdminDlqListPayload;
import com.pulsehub.api.api.dto.AdminDlqReplayPayload;
import com.pulsehub.api.api.dto.AdminEventBlockPayload;
import com.pulsehub.api.api.dto.AdminOpsAlertConfigPayload;
import com.pulsehub.api.api.dto.AdminOpsAlertTestPayload;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminOverviewResponse;
import com.pulsehub.api.api.dto.AdminPipelineRunItem;
import com.pulsehub.api.api.dto.AdminSafetyStatsPayload;
import com.pulsehub.api.api.dto.AdminSourceDeletePayload;
import com.pulsehub.api.api.dto.AdminSourceItem;
import com.pulsehub.api.api.dto.AdminSourceRunStat;
import com.pulsehub.api.api.dto.AdminSourceTestPayload;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload;
import com.pulsehub.api.api.dto.AdminUserItem;
import com.pulsehub.api.api.dto.AdminUserPageResponse;
import com.pulsehub.api.api.dto.AdminUserRevokeSessionsPayload;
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
import com.pulsehub.api.service.AdminAuditLogService;
import com.pulsehub.api.service.AdminGovernanceService;
import com.pulsehub.api.service.AdminOpsAlertService;
import com.pulsehub.api.service.AdminOpsService;
import com.pulsehub.api.service.AdminOverviewService;
import com.pulsehub.api.service.AdminSourceChannelService;
import com.pulsehub.api.service.AdminSystemHealthService;
import java.util.Map;
import org.mockito.ArgumentCaptor;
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

@WebMvcTest(controllers = {
        AuthController.class,
        AdminOverviewController.class,
        AdminSourceChannelController.class,
        AdminOpsController.class,
        AdminGovernanceController.class,
        AdminAiBillingController.class,
        AdminHealthAlertController.class,
        EventController.class
})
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
    private AdminGovernanceService adminGovernanceService;

    @MockitoBean
    private AdminAuditLogService adminAuditLogService;

    @MockitoBean
    private AdminSystemHealthService adminSystemHealthService;

    @MockitoBean
    private AdminOpsAlertService adminOpsAlertService;

    @MockitoBean
    private AdminSourceChannelService adminSourceChannelService;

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
                        .content("{\"enabled\":true,\"reason\":\"maintenance\"}"),
                post("/api/v1/admin/events/evt_1/block")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"manual_block\"}"),
                get("/api/v1/admin/users"),
                patch("/api/v1/admin/users/usr_2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"disabled\"}"),
                post("/api/v1/admin/users/usr_2/revoke-sessions"),
                get("/api/v1/admin/audit-logs"),
                get("/api/v1/admin/system-health"),
                get("/api/v1/admin/ops/alerts/config"),
                put("/api/v1/admin/ops/alerts/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cooldown_seconds\":600,\"dlq_alert_threshold\":10}"),
                post("/api/v1/admin/ops/alerts/test"),
                post("/api/v1/admin/ops/refresh-trends")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"days\":7}"),
                post("/api/v1/admin/ops/hydrate-short-articles")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"limit\":50}"),
                delete("/api/v1/admin/dlq/1732548000-0"),
                post("/api/v1/admin/dlq/batch-replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entry_ids\":[\"1732548000-0\"]}"),
                post("/api/v1/admin/dlq/batch-delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entry_ids\":[\"1732548000-0\"]}"),
                post("/api/v1/admin/sources")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source_id\":\"s1\",\"name\":\"S1\",\"region\":\"domestic\",\"connector_type\":\"rss\",\"base_url\":\"https://example.org/rss\",\"use_proxy\":false,\"default_channel_key\":\"ai_tech\",\"max_items_per_run\":10,\"enabled\":true}"),
                delete("/api/v1/admin/sources/s1"),
                post("/api/v1/admin/sources/s1/test"),
                get("/api/v1/admin/channels"),
                post("/api/v1/admin/channels")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel_key\":\"c1\",\"display_name\":\"C1\",\"sort_order\":1,\"enabled\":true}"),
                patch("/api/v1/admin/channels/c1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}")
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
                        .content("{\"enabled\":true,\"reason\":\"maintenance\"}"),
                post("/api/v1/admin/events/evt_1/block")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"manual_block\"}"),
                get("/api/v1/admin/users").header("Authorization", "Bearer " + userToken),
                patch("/api/v1/admin/users/usr_2")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"disabled\"}"),
                post("/api/v1/admin/users/usr_2/revoke-sessions").header("Authorization", "Bearer " + userToken),
                get("/api/v1/admin/audit-logs").header("Authorization", "Bearer " + userToken),
                get("/api/v1/admin/system-health").header("Authorization", "Bearer " + userToken),
                get("/api/v1/admin/ops/alerts/config").header("Authorization", "Bearer " + userToken),
                put("/api/v1/admin/ops/alerts/config")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cooldown_seconds\":600,\"dlq_alert_threshold\":10}"),
                post("/api/v1/admin/ops/alerts/test").header("Authorization", "Bearer " + userToken),
                post("/api/v1/admin/ops/refresh-trends")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"days\":7}"),
                post("/api/v1/admin/ops/hydrate-short-articles")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"limit\":50}"),
                delete("/api/v1/admin/dlq/1732548000-0").header("Authorization", "Bearer " + userToken),
                post("/api/v1/admin/dlq/batch-replay")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entry_ids\":[\"1732548000-0\"]}"),
                post("/api/v1/admin/dlq/batch-delete")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entry_ids\":[\"1732548000-0\"]}"),
                post("/api/v1/admin/sources")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source_id\":\"s1\",\"name\":\"S1\",\"region\":\"domestic\",\"connector_type\":\"rss\",\"base_url\":\"https://example.org/rss\",\"use_proxy\":false,\"default_channel_key\":\"ai_tech\",\"max_items_per_run\":10,\"enabled\":true}"),
                delete("/api/v1/admin/sources/s1").header("Authorization", "Bearer " + userToken),
                post("/api/v1/admin/sources/s1/test").header("Authorization", "Bearer " + userToken),
                get("/api/v1/admin/channels").header("Authorization", "Bearer " + userToken),
                post("/api/v1/admin/channels")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel_key\":\"c1\",\"display_name\":\"C1\",\"sort_order\":1,\"enabled\":true}"),
                patch("/api/v1/admin/channels/c1")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}")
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
        when(adminSourceChannelService.listSources()).thenReturn(List.of(sourceItem));
        when(adminSourceChannelService.updateSource(eq("ithome"), any(), any(), any())).thenReturn(
                new AdminSourceItem(
                        "ithome", "IT之家", "domestic", "rss", "ai_tech",
                        false, 30, false, "closed", 0, null, null, null
                )
        );
        when(adminSourceChannelService.resetSourceCircuit(eq("ithome"), any(), any())).thenReturn(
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
        when(adminAiBillingService.resetAiBudgetCircuit()).thenReturn(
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

        ArgumentCaptor<AdminAuditLogService.AuditEntryInput> auditCaptor =
                ArgumentCaptor.forClass(AdminAuditLogService.AuditEntryInput.class);
        verify(adminAuditLogService, org.mockito.Mockito.atLeast(5)).record(auditCaptor.capture());
        List<String> recordedActions = auditCaptor.getAllValues().stream()
                .map(AdminAuditLogService.AuditEntryInput::action)
                .toList();
        org.assertj.core.api.Assertions.assertThat(recordedActions).contains(
                "ops.crawl",
                "dlq.replay",
                "ai_budget.reset_circuit",
                "ai_budget.config",
                "ai_budget.emergency_stop"
        );
        verify(adminSourceChannelService).updateSource(eq("ithome"), any(), any(), any());
        verify(adminSourceChannelService).resetSourceCircuit(eq("ithome"), any(), any());
    }

    @Test
    void slice13GovernanceAndAuditEndpointsReturnSnakeCaseAndNeverExposeUserSecrets() throws Exception {
        String adminToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro")
        );

        when(adminGovernanceService.blockEvent(eq("evt_99"), any(), any())).thenReturn(
                new AdminEventBlockPayload("evt_99", "evt_99", "blocked", "sensitive_topic", 3L, true, "cmd_blk_9", false)
        );
        mockMvc.perform(post("/api/v1/admin/events/evt_99/block")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"sensitive_topic\",\"note\":\"manual review\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.event_id").value("evt_99"))
                .andExpect(jsonPath("$.data.safety_status").value("blocked"))
                .andExpect(jsonPath("$.data.articles_blocked").value(3))
                .andExpect(jsonPath("$.data.qdrant_sync_queued").value(true))
                .andExpect(jsonPath("$.data.command_id").value("cmd_blk_9"))
                .andExpect(jsonPath("$.data.already_blocked").value(false));

        AdminUserItem userItem = new AdminUserItem(
                "usr_2", "bob@example.com", "Bob", "user", "pro", "active", true, 2L, 4L,
                Instant.parse("2026-12-20T08:00:00Z"), Instant.parse("2026-12-22T08:00:00Z")
        );
        when(adminGovernanceService.listUsers(any())).thenReturn(
                new AdminUserPageResponse(1, 20, 1L, List.of(userItem))
        );
        mockMvc.perform(get("/api/v1/admin/users?q=bob&status=active")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].user_id").value("usr_2"))
                .andExpect(jsonPath("$.data.items[0].plan_tier").value("pro"))
                .andExpect(jsonPath("$.data.items[0].radar_count").value(4))
                .andExpect(content().string(not(containsString("password_hash"))))
                .andExpect(content().string(not(containsString("rss_token"))));

        when(adminGovernanceService.updateUser(eq("usr_2"), any(), any())).thenReturn(
                new AdminUserItem(
                        "usr_2", "bob@example.com", "Bob", "user", "pro", "disabled", true, 3L, 4L,
                        Instant.parse("2026-12-20T08:00:00Z"), Instant.parse("2026-12-22T09:00:00Z")
                )
        );
        mockMvc.perform(patch("/api/v1/admin/users/usr_2")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"disabled\",\"reason\":\"policy\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("disabled"))
                .andExpect(jsonPath("$.data.token_version").value(3));

        when(adminGovernanceService.revokeUserSessions(eq("usr_2"), any(), any())).thenReturn(
                new AdminUserRevokeSessionsPayload("usr_2", 4L, true)
        );
        mockMvc.perform(post("/api/v1/admin/users/usr_2/revoke-sessions")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"force logout\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user_id").value("usr_2"))
                .andExpect(jsonPath("$.data.token_version").value(4))
                .andExpect(jsonPath("$.data.revoked").value(true));

        when(adminAuditLogService.listAuditLogs(any())).thenReturn(
                new AdminAuditLogPageResponse(
                        1, 20, 1L,
                        List.of(new AdminAuditLogItem(
                                "aud_1", "usr_admin", "admin@pulsehub.local", "127.0.0.1",
                                "event.block", "event", "evt_99", "sensitive_topic",
                                Map.of("safety_status", "passed"), Map.of("safety_status", "blocked"),
                                Instant.parse("2026-12-22T09:10:00Z")
                        ))
                )
        );
        mockMvc.perform(get("/api/v1/admin/audit-logs?action=event.block&target_type=event")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].audit_id").value("aud_1"))
                .andExpect(jsonPath("$.data.items[0].action").value("event.block"))
                .andExpect(jsonPath("$.data.items[0].target_type").value("event"))
                .andExpect(jsonPath("$.data.items[0].after.safety_status").value("blocked"));
    }

    @Test
    void slice14ObservabilityDlqAndOpsEndpointsWorkAndRecordAuditLogsForAdmin() throws Exception {
        String adminToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro")
        );

        when(adminSystemHealthService.getSystemHealth()).thenReturn(new AdminSystemHealthPayload(
                "UP",
                Instant.parse("2026-12-22T14:00:00Z"),
                Map.of(
                        "mongo", new AdminSystemHealthPayload.DependencyStatus("UP", 2L, null),
                        "redis", new AdminSystemHealthPayload.DependencyStatus("UP", 1L, null)
                ),
                List.of(new AdminSystemHealthPayload.WorkerHeartbeatStatus(
                        "consumer", true, "worker-1", Instant.parse("2026-12-22T13:59:50Z"), 10L
                )),
                List.of(new AdminSystemHealthPayload.StreamBacklogStatus("pulse:dlq", 0L, 0L)),
                new AdminSystemHealthPayload.AlertStatus(true, false, 1800, List.of())
        ));
        mockMvc.perform(get("/api/v1/admin/system-health")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.overall_status").value("UP"))
                .andExpect(jsonPath("$.data.dependencies.mongo.latency_ms").value(2))
                .andExpect(jsonPath("$.data.workers[0].role").value("consumer"))
                .andExpect(jsonPath("$.data.alerts.webhook_configured").value(true));

        AdminOpsAlertConfigPayload alertCfg = new AdminOpsAlertConfigPayload(
                "database",
                true,
                "database",
                "feishu",
                "https://open.feishu.cn/.../****9988",
                true,
                "env",
                "ops@example.com",
                600,
                5,
                false,
                true,
                Instant.parse("2026-12-22T16:50:00Z"),
                "admin@pulsehub.local"
        );
        when(adminOpsAlertService.getConfig()).thenReturn(alertCfg);
        mockMvc.perform(get("/api/v1/admin/ops/alerts/config")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source").value("database"))
                .andExpect(jsonPath("$.data.webhook_source").value("database"))
                .andExpect(jsonPath("$.data.webhook_channel_type").value("feishu"))
                .andExpect(jsonPath("$.data.webhook_url_masked").value("https://open.feishu.cn/.../****9988"))
                .andExpect(jsonPath("$.data.email_source").value("env"))
                .andExpect(jsonPath("$.data.cooldown_seconds").value(600))
                .andExpect(jsonPath("$.data.dlq_alert_threshold").value(5))
                .andExpect(jsonPath("$.data.env_email_fallback_available").value(true));

        when(adminOpsAlertService.updateConfig(any(), any(), any())).thenReturn(alertCfg);
        mockMvc.perform(put("/api/v1/admin/ops/alerts/config")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"webhook_url\":\"https://open.feishu.cn/open-apis/bot/v2/hook/secret9988\",\"cooldown_seconds\":600,\"dlq_alert_threshold\":5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.webhook_url_masked").value("https://open.feishu.cn/.../****9988"))
                .andExpect(jsonPath("$.data.dlq_alert_threshold").value(5));

        when(adminOpsAlertService.sendTestAlert(any(), any()))
                .thenReturn(new AdminOpsAlertTestPayload(true, 1, 1, "Webhook(feishu): 成功"));
        mockMvc.perform(post("/api/v1/admin/ops/alerts/test")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sent").value(true))
                .andExpect(jsonPath("$.data.channels_succeeded").value(1));

        when(adminOpsService.triggerTrendsRefresh(7, "usr_admin"))
                .thenReturn(new AdminOpsCommandPayload("cmd_tr_1", "trends.refresh", null, true));
        mockMvc.perform(post("/api/v1/admin/ops/refresh-trends")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"days\":7}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.event_type").value("trends.refresh"));

        when(adminOpsService.triggerHydrateShortArticles(50, "ithome", "usr_admin"))
                .thenReturn(new AdminOpsCommandPayload("cmd_hy_1", "content.hydrate_short_articles", "ithome", true));
        mockMvc.perform(post("/api/v1/admin/ops/hydrate-short-articles")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"limit\":50,\"source_id\":\"ithome\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.event_type").value("content.hydrate_short_articles"));

        when(adminOpsService.deleteDlqEntry("1732548000-0"))
                .thenReturn(new AdminDlqDeletePayload("1732548000-0", true));
        mockMvc.perform(delete("/api/v1/admin/dlq/1732548000-0")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true));

        when(adminOpsService.batchReplayDlq(List.of("1732548000-0")))
                .thenReturn(new AdminDlqBatchReplayPayload(1, 1, 0, List.of()));
        mockMvc.perform(post("/api/v1/admin/dlq/batch-replay")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entry_ids\":[\"1732548000-0\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(1));

        when(adminOpsService.batchDeleteDlq(List.of("1732548000-0")))
                .thenReturn(new AdminDlqBatchDeletePayload(1, 1L));
        mockMvc.perform(post("/api/v1/admin/dlq/batch-delete")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entry_ids\":[\"1732548000-0\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(1));

        ArgumentCaptor<AdminAuditLogService.AuditEntryInput> auditCaptor =
                ArgumentCaptor.forClass(AdminAuditLogService.AuditEntryInput.class);
        verify(adminAuditLogService, org.mockito.Mockito.atLeast(5)).record(auditCaptor.capture());
        List<String> actions = auditCaptor.getAllValues().stream()
                .map(AdminAuditLogService.AuditEntryInput::action)
                .toList();
        org.assertj.core.api.Assertions.assertThat(actions).contains(
                "ops.trends_refresh",
                "ops.hydrate_short_articles",
                "dlq.delete",
                "dlq.batch_replay",
                "dlq.batch_delete"
        );
    }

    @Test
    void slice15SourceAndChannelCrudEndpointsReturnSnakeCaseForAdmin() throws Exception {
        String adminToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro")
        );

        AdminSourceItem sourceItem = new AdminSourceItem(
                "custom_rss", "自定义源", "domestic", "rss", "ai_tech",
                false, 20, true, "closed", 0, null, null, null, "https://example.org/rss.xml"
        );
        when(adminSourceChannelService.createSource(any(), any(), any())).thenReturn(sourceItem);
        when(adminSourceChannelService.updateSource(eq("custom_rss"), any(), any(), any())).thenReturn(sourceItem);
        when(adminSourceChannelService.deleteSource(eq("custom_rss"), any(), any()))
                .thenReturn(new AdminSourceDeletePayload("custom_rss", true));
        when(adminSourceChannelService.testSource(eq("custom_rss"), any(), any()))
                .thenReturn(new AdminSourceTestPayload(
                        "custom_rss", true, 200, 120L, "application/rss+xml", 5, false, "ok"
                ));

        mockMvc.perform(post("/api/v1/admin/sources")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"source_id":"custom_rss","name":"自定义源","region":"domestic","connector_type":"rss","base_url":"https://example.org/rss.xml","use_proxy":false,"default_channel_key":"ai_tech","max_items_per_run":20,"enabled":true}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.source_id").value("custom_rss"))
                .andExpect(jsonPath("$.data.base_url").value("https://example.org/rss.xml"));

        mockMvc.perform(patch("/api/v1/admin/sources/custom_rss")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"自定义源\",\"max_items_per_run\":20}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.source_id").value("custom_rss"));

        mockMvc.perform(post("/api/v1/admin/sources/custom_rss/test")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ok").value(true))
                .andExpect(jsonPath("$.data.preview_count").value(5))
                .andExpect(jsonPath("$.data.proxy_skipped").value(false));

        mockMvc.perform(delete("/api/v1/admin/sources/custom_rss")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true));

        AdminChannelItem ch = new AdminChannelItem(
                "ai_tech", "AI 与科技", "科技资讯", 1, true,
                new AdminChannelItem.CompliancePolicyDto(true, true),
                Instant.parse("2026-12-22T14:00:00Z")
        );
        when(adminSourceChannelService.listChannels()).thenReturn(List.of(ch));
        when(adminSourceChannelService.createChannel(any(), any(), any())).thenReturn(ch);
        when(adminSourceChannelService.updateChannel(eq("ai_tech"), any(), any(), any())).thenReturn(ch);

        mockMvc.perform(get("/api/v1/admin/channels")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].channel_key").value("ai_tech"))
                .andExpect(jsonPath("$.data[0].compliance_policy.forbid_investment_advice").value(true));

        mockMvc.perform(post("/api/v1/admin/channels")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"channel_key":"science_lab","display_name":"前沿科学","description":"desc","sort_order":6,"enabled":true,"compliance_policy":{"forbid_investment_advice":true,"forbid_stock_recommendation":true}}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.channel_key").value("ai_tech"));

        mockMvc.perform(patch("/api/v1/admin/channels/ai_tech")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"display_name\":\"AI 与科技前沿\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.channel_key").value("ai_tech"));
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

        // Weak letter-only or digit-only password fails bean validation -> 400 / 40001
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\",\"password\":\"onlyletters\",\"email_code\":\"123456\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.message", containsString("letter")))
                .andExpect(jsonPath("$.message", containsString("digit")));

        mockMvc.perform(post("/api/v1/auth/password/reset")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"alice@example.com\",\"email_code\":\"654321\",\"new_password\":\"12345678\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.message", containsString("letter")))
                .andExpect(jsonPath("$.message", containsString("digit")));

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
