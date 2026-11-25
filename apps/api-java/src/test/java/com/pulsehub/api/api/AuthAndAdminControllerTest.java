package com.pulsehub.api.api;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.AdminOverviewResponse;
import com.pulsehub.api.api.dto.AuthMeResponse;
import com.pulsehub.api.api.dto.AuthTokenResponse;
import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.KeyMetricDto;
import com.pulsehub.api.api.dto.QuotaItemResponse;
import com.pulsehub.api.api.dto.RssTokenResponse;
import com.pulsehub.api.api.dto.SourceMosaicDto;
import com.pulsehub.api.api.dto.TimelineNodeDto;
import com.pulsehub.api.api.dto.UserProfileResponse;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.security.AuthInterceptor;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.service.AdminOverviewService;
import com.pulsehub.api.service.AuthService;
import com.pulsehub.api.service.EventQueryService;
import com.pulsehub.api.service.EventSummaryCommandService;
import com.pulsehub.api.service.MarkdownBriefRenderer;
import java.time.Instant;
import java.util.List;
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
    private AdminOverviewService adminOverviewService;

    @MockitoBean
    private EventQueryService eventQueryService;

    @MockitoBean
    private EventSummaryCommandService summaryCommandService;

    @MockitoBean
    private QuotaService quotaService;

    @MockitoBean
    private SlidingWindowRateLimiter rateLimiter;

    @Test
    void registerAndLoginReturn201And200WithSnakeCasePayload() throws Exception {
        UserProfileResponse profile = new UserProfileResponse(
                "usr_001", "alice@example.com", "Alice", "user", "beta_free", List.of(), Instant.parse("2026-11-25T10:00:00Z")
        );
        AuthTokenResponse tokenResponse = new AuthTokenResponse("jwt-token", "Bearer", 86400L, profile);
        when(authService.register(any(), any())).thenReturn(tokenResponse);
        when(authService.login(any(), any())).thenReturn(tokenResponse);

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"alice@example.com","password":"Password123!","display_name":"Alice"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.access_token").value("jwt-token"))
                .andExpect(jsonPath("$.data.user.plan_tier").value("beta_free"));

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
                new AdminOverviewResponse(12, 8, 45, 20, 3, 1.25, 5.0, false, 26, 1)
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
                .andExpect(jsonPath("$.data.sources_open_circuit_total").value(1));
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
}
