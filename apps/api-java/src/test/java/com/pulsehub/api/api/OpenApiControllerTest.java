package com.pulsehub.api.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.ApiKeyItemDto;
import com.pulsehub.api.api.dto.ApiKeyListResponse;
import com.pulsehub.api.api.dto.ChannelResponse;
import com.pulsehub.api.api.dto.CreateApiKeyRequest;
import com.pulsehub.api.api.dto.CreateApiKeyResponse;
import com.pulsehub.api.api.dto.EventPageResponse;
import com.pulsehub.api.api.dto.EventQuery;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.domain.ApiKeyDocument;
import com.pulsehub.api.domain.QuotaUsageDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.RateLimitResult;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.ApiKeyRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthInterceptor;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.security.OpenApiAuthInterceptor;
import com.pulsehub.api.service.ApiKeyService;
import com.pulsehub.api.service.ChannelService;
import com.pulsehub.api.service.EffectivePlanService;
import com.pulsehub.api.service.EventQueryService;
import com.pulsehub.api.service.RadarWorkspaceService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {
        DeveloperApiKeyController.class,
        OpenApiController.class
})
@Import({
        GlobalExceptionHandler.class,
        WebConfig.class,
        AuthInterceptor.class,
        OpenApiAuthInterceptor.class,
        JwtTokenProvider.class
})
class OpenApiControllerTest {

    private static final String SAMPLE_KEY = "ph_live_a1b2c3d4_00112233445566778899aabbccddeeff";
    private static final String SAMPLE_HASH = ApiKeyService.hashKey(SAMPLE_KEY);

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private ApiKeyService apiKeyService;

    @MockitoBean
    private ChannelService channelService;

    @MockitoBean
    private EventQueryService eventQueryService;

    @MockitoBean
    private RadarWorkspaceService radarWorkspaceService;

    @MockitoBean
    private ApiKeyRepository apiKeyRepository;

    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private EffectivePlanService effectivePlanService;

    @MockitoBean
    private SlidingWindowRateLimiter rateLimiter;

    @MockitoBean
    private QuotaService quotaService;

    @MockitoBean
    private MongoTemplate mongoTemplate;

    @Test
    void developerEndpointsRequireJwtAndServeSnakeCasePayloads() throws Exception {
        mockMvc.perform(get("/api/v1/developer/api-keys"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        String token = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_01", "dev@example.com", "user", "beta_free"));
        Instant now = Instant.parse("2026-12-23T08:00:00Z");
        ApiKeyItemDto item = new ApiKeyItemDto(
                "apk_01", "BI 看板", "ph_live_a1b2c3d4", "ph_live_a1b2c3d4••••••••",
                List.of("events:read", "channels:read"), "active", null, null, 0L, null, now
        );

        when(apiKeyService.listApiKeys(any())).thenReturn(new ApiKeyListResponse(
                1, 2, "beta_free", 12, 500, List.of("events:read", "channels:read", "radars:read"), List.of(item)
        ));
        when(apiKeyService.createApiKey(any(), any(CreateApiKeyRequest.class)))
                .thenReturn(new CreateApiKeyResponse(SAMPLE_KEY, item));
        ApiKeyItemDto revoked = new ApiKeyItemDto(
                "apk_01", "BI 看板", "ph_live_a1b2c3d4", "ph_live_a1b2c3d4••••••••",
                List.of("events:read", "channels:read"), "revoked", null, null, 0L, now, now
        );
        when(apiKeyService.revokeApiKey(any(), eq("apk_01"))).thenReturn(revoked);

        mockMvc.perform(get("/api/v1/developer/api-keys")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.active_key_count").value(1))
                .andExpect(jsonPath("$.data.max_active_keys").value(2))
                .andExpect(jsonPath("$.data.effective_plan_tier").value("beta_free"))
                .andExpect(jsonPath("$.data.daily_quota_used").value(12))
                .andExpect(jsonPath("$.data.daily_quota_limit").value(500))
                .andExpect(jsonPath("$.data.items[0].key_id").value("apk_01"));

        mockMvc.perform(post("/api/v1/developer/api-keys")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"BI 看板","scopes":["events:read","channels:read"],"expires_in_days":90}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.api_key").value(SAMPLE_KEY))
                .andExpect(jsonPath("$.data.item.key_masked").value("ph_live_a1b2c3d4••••••••"));

        mockMvc.perform(delete("/api/v1/developer/api-keys/apk_01")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("revoked"));
    }

    @Test
    void openApiRejectsJwtOnlyAndEnforcesScopeRateLimitQuotaAndKeywordMode() throws Exception {
        String token = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_01", "dev@example.com", "user", "beta_free"));

        mockMvc.perform(get("/api/v1/open/channels")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        stubValidKey(List.of("events:read", "channels:read", "radars:read"), 59, 499);
        when(channelService.listEnabledChannels()).thenReturn(List.of(
                new ChannelResponse("ai_tech", "AI 与科技", "desc", 1, true)
        ));
        when(eventQueryService.listEvents(any(EventQuery.class)))
                .thenReturn(new EventPageResponse(1, 50, 0, List.of()));
        when(eventQueryService.getEventDetail("evt_blocked"))
                .thenThrow(new PulseHubException(ErrorCode.EVENT_NOT_FOUND));
        when(radarWorkspaceService.listRadars("usr_01")).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/open/channels")
                        .header("X-API-Key", SAMPLE_KEY))
                .andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Limit", "60"))
                .andExpect(header().string("X-RateLimit-Remaining", "59"))
                .andExpect(header().exists("X-RateLimit-Reset"))
                .andExpect(header().string("X-Quota-Limit", "500"))
                .andExpect(header().string("X-Quota-Remaining", "499"))
                .andExpect(header().exists("X-Quota-Reset"))
                .andExpect(jsonPath("$.data.items[0].channel_key").value("ai_tech"));

        mockMvc.perform(get("/api/v1/open/events")
                        .header("X-API-Key", SAMPLE_KEY)
                        .param("channel", "ai_tech")
                        .param("q", "大模型")
                        .param("page", "1")
                        .param("size", "200"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<EventQuery> queryCaptor = ArgumentCaptor.forClass(EventQuery.class);
        org.mockito.Mockito.verify(eventQueryService).listEvents(queryCaptor.capture());
        EventQuery captured = queryCaptor.getValue();
        assertThat(captured.channelKey()).isEqualTo("ai_tech");
        assertThat(captured.pageSize()).isEqualTo(50);
        assertThat(captured.searchMode()).isEqualTo("keyword");

        mockMvc.perform(get("/api/v1/open/events/evt_blocked")
                        .header("X-API-Key", SAMPLE_KEY))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401))
                .andExpect(content().string(not(containsString("secret_title"))));

        mockMvc.perform(get("/api/v1/open/radars")
                        .header("X-API-Key", SAMPLE_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray());
    }

    @Test
    void openApiRejectsMissingScopeWith403() throws Exception {
        stubValidKey(List.of("channels:read"), 59, 499);
        mockMvc.perform(get("/api/v1/open/events")
                        .header("X-API-Key", SAMPLE_KEY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
    }

    private void stubValidKey(List<String> scopes, int rlRemaining, int quotaRemaining) {
        when(apiKeyRepository.findByKeyHash(SAMPLE_HASH)).thenReturn(Optional.of(new ApiKeyDocument(
                "m1", "apk_01", "usr_01", "ws_01", "Key", "ph_live_a1b2c3d4",
                "ph_live_a1b2c3d4••••••••", SAMPLE_HASH, scopes,
                ApiKeyDocument.STATUS_ACTIVE, null, null, 0L, null, Instant.now(), "1.0"
        )));
        when(userRepository.findByUserId("usr_01")).thenReturn(Optional.of(new UserDocument(
                "u1", "usr_01", "ws_01", "dev@example.com", "Dev", "hash",
                "user", "beta_free", List.of(), "rss_1", "active", Instant.now(), Instant.now(), "1.0"
        )));
        when(rateLimiter.checkAndConsume(RateLimitPolicies.OPEN_API, "apk_01"))
                .thenReturn(new RateLimitResult(true, 60, rlRemaining, Instant.now().getEpochSecond() + 60L));
        when(effectivePlanService.resolvePlanTier("usr_01", "beta_free")).thenReturn("beta_free");
        when(quotaService.resolveLimit("beta_free", QuotaMetric.API_REQUESTS)).thenReturn(500);
        when(quotaService.consume("usr_01", "beta_free", QuotaMetric.API_REQUESTS))
                .thenReturn(new QuotaUsageDocument("q1", "usr_01", "2026-12-23", "api_requests",
                        500 - quotaRemaining, 500, Instant.now(), "1.0"));
    }
}
