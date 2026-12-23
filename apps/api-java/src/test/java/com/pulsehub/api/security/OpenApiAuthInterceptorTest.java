package com.pulsehub.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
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
import com.pulsehub.api.service.ApiKeyService;
import com.pulsehub.api.service.EffectivePlanService;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

class OpenApiAuthInterceptorTest {

    private static final String SAMPLE_KEY = "ph_live_a1b2c3d4_00112233445566778899aabbccddeeff";
    private static final String SAMPLE_HASH = ApiKeyService.hashKey(SAMPLE_KEY);

    private ApiKeyRepository apiKeyRepo;
    private UserRepository userRepo;
    private EffectivePlanService planService;
    private SlidingWindowRateLimiter rateLimiter;
    private QuotaService quotaService;
    private MongoTemplate mongoTemplate;
    private OpenApiAuthInterceptor interceptor;
    private HandlerMethod eventsHandler;

    static class DummyOpenController {
        @RequireApiScope("events:read")
        public void listEvents() {
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        apiKeyRepo = mock(ApiKeyRepository.class);
        userRepo = mock(UserRepository.class);
        planService = mock(EffectivePlanService.class);
        rateLimiter = mock(SlidingWindowRateLimiter.class);
        quotaService = mock(QuotaService.class);
        mongoTemplate = mock(MongoTemplate.class);
        interceptor = new OpenApiAuthInterceptor(apiKeyRepo, userRepo, planService, rateLimiter, quotaService, mongoTemplate);
        Method method = DummyOpenController.class.getMethod("listEvents");
        eventsHandler = new HandlerMethod(new DummyOpenController(), method);
    }

    @Test
    void rejectsMissingOrJwtCredentials() {
        MockHttpServletRequest jwtOnly = new MockHttpServletRequest();
        jwtOnly.addHeader("Authorization", "Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        assertThatThrownBy(() -> interceptor.preHandle(jwtOnly, resp, eventsHandler))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        MockHttpServletRequest jwtInApiKey = new MockHttpServletRequest();
        jwtInApiKey.addHeader("X-API-Key", "eyJhbGciOiJIUzI1NiJ9.payload.sig");

        assertThatThrownBy(() -> interceptor.preHandle(jwtInApiKey, resp, eventsHandler))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        verify(apiKeyRepo, never()).findByKeyHash(any());
    }

    @Test
    void rejectsRevokedExpiredAndInactiveOwnerKeys() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-API-Key", SAMPLE_KEY);
        MockHttpServletResponse resp = new MockHttpServletResponse();

        ApiKeyDocument revoked = sampleKey(ApiKeyDocument.STATUS_REVOKED, null, List.of("events:read"));
        when(apiKeyRepo.findByKeyHash(SAMPLE_HASH)).thenReturn(Optional.of(revoked));
        assertThatThrownBy(() -> interceptor.preHandle(req, resp, eventsHandler))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        ApiKeyDocument expired = sampleKey(ApiKeyDocument.STATUS_ACTIVE,
                Instant.now().minus(1, ChronoUnit.MINUTES), List.of("events:read"));
        when(apiKeyRepo.findByKeyHash(SAMPLE_HASH)).thenReturn(Optional.of(expired));
        assertThatThrownBy(() -> interceptor.preHandle(req, resp, eventsHandler))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);

        ApiKeyDocument active = sampleKey(ApiKeyDocument.STATUS_ACTIVE,
                Instant.now().plus(1, ChronoUnit.DAYS), List.of("events:read"));
        when(apiKeyRepo.findByKeyHash(SAMPLE_HASH)).thenReturn(Optional.of(active));
        when(userRepo.findByUserId("usr_01")).thenReturn(Optional.of(sampleUser("disabled")));
        assertThatThrownBy(() -> interceptor.preHandle(req, resp, eventsHandler))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);
    }

    @Test
    void rejectsMissingScopeWith40301() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-API-Key", SAMPLE_KEY);
        MockHttpServletResponse resp = new MockHttpServletResponse();

        when(apiKeyRepo.findByKeyHash(SAMPLE_HASH))
                .thenReturn(Optional.of(sampleKey(ApiKeyDocument.STATUS_ACTIVE, null, List.of("channels:read"))));
        when(userRepo.findByUserId("usr_01")).thenReturn(Optional.of(sampleUser("active")));

        assertThatThrownBy(() -> interceptor.preHandle(req, resp, eventsHandler))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);

        verify(rateLimiter, never()).checkAndConsume(any(), any());
    }

    @Test
    void writesRateLimitHeadersAndRetryAfterOn429() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-API-Key", SAMPLE_KEY);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        long reset = Instant.now().getEpochSecond() + 42L;

        when(apiKeyRepo.findByKeyHash(SAMPLE_HASH))
                .thenReturn(Optional.of(sampleKey(ApiKeyDocument.STATUS_ACTIVE, null, List.of("events:read"))));
        when(userRepo.findByUserId("usr_01")).thenReturn(Optional.of(sampleUser("active")));
        when(rateLimiter.checkAndConsume(RateLimitPolicies.OPEN_API, "apk_01"))
                .thenReturn(new RateLimitResult(false, 60, 0, reset));

        assertThatThrownBy(() -> interceptor.preHandle(req, resp, eventsHandler))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.RATE_LIMITED);

        assertThat(resp.getHeader("X-RateLimit-Limit")).isEqualTo("60");
        assertThat(resp.getHeader("X-RateLimit-Remaining")).isEqualTo("0");
        assertThat(resp.getHeader("X-RateLimit-Reset")).isEqualTo(String.valueOf(reset));
        assertThat(Long.parseLong(resp.getHeader("Retry-After"))).isGreaterThanOrEqualTo(1L);
        verify(quotaService, never()).consume(any(), any(), any());
    }

    @Test
    void writesQuotaExhaustedHeadersOn40302() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-API-Key", SAMPLE_KEY);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        long reset = Instant.now().getEpochSecond() + 60L;

        when(apiKeyRepo.findByKeyHash(SAMPLE_HASH))
                .thenReturn(Optional.of(sampleKey(ApiKeyDocument.STATUS_ACTIVE, null, List.of("events:read"))));
        when(userRepo.findByUserId("usr_01")).thenReturn(Optional.of(sampleUser("active")));
        when(rateLimiter.checkAndConsume(RateLimitPolicies.OPEN_API, "apk_01"))
                .thenReturn(new RateLimitResult(true, 60, 59, reset));
        when(planService.resolvePlanTier("usr_01", "beta_free")).thenReturn("beta_free");
        when(quotaService.resolveLimit("beta_free", QuotaMetric.API_REQUESTS)).thenReturn(500);
        when(quotaService.consume("usr_01", "beta_free", QuotaMetric.API_REQUESTS))
                .thenThrow(new PulseHubException(ErrorCode.QUOTA_EXCEEDED, "daily quota exceeded"));

        assertThatThrownBy(() -> interceptor.preHandle(req, resp, eventsHandler))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.QUOTA_EXCEEDED);

        assertThat(resp.getHeader("X-Quota-Limit")).isEqualTo("500");
        assertThat(resp.getHeader("X-Quota-Remaining")).isEqualTo("0");
        assertThat(resp.getHeader("X-Quota-Reset")).isNotBlank();
        verify(mongoTemplate, never()).updateFirst(any(Query.class), any(Update.class), eq(ApiKeyDocument.class));
    }

    @Test
    void happyPathSetsHeadersIncrementsUsageAndBindsPrincipal() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("X-API-Key", SAMPLE_KEY);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        long reset = Instant.now().getEpochSecond() + 60L;

        when(apiKeyRepo.findByKeyHash(SAMPLE_HASH))
                .thenReturn(Optional.of(sampleKey(ApiKeyDocument.STATUS_ACTIVE, null, List.of("events:read", "radars:read"))));
        when(userRepo.findByUserId("usr_01")).thenReturn(Optional.of(sampleUser("active")));
        when(rateLimiter.checkAndConsume(RateLimitPolicies.OPEN_API, "apk_01"))
                .thenReturn(new RateLimitResult(true, 60, 58, reset));
        when(planService.resolvePlanTier("usr_01", "beta_free")).thenReturn("pro");
        when(quotaService.resolveLimit("pro", QuotaMetric.API_REQUESTS)).thenReturn(10000);
        when(quotaService.consume("usr_01", "pro", QuotaMetric.API_REQUESTS))
                .thenReturn(new QuotaUsageDocument("q1", "usr_01", "2026-12-23", "api_requests", 13, 10000, Instant.now(), "1.0"));

        boolean allowed = interceptor.preHandle(req, resp, eventsHandler);

        assertThat(allowed).isTrue();
        assertThat(resp.getHeader("X-RateLimit-Limit")).isEqualTo("60");
        assertThat(resp.getHeader("X-RateLimit-Remaining")).isEqualTo("58");
        assertThat(resp.getHeader("X-RateLimit-Reset")).isEqualTo(String.valueOf(reset));
        assertThat(resp.getHeader("X-Quota-Limit")).isEqualTo("10000");
        assertThat(resp.getHeader("X-Quota-Remaining")).isEqualTo("9987");
        assertThat(resp.getHeader("X-Quota-Reset")).isNotBlank();

        verify(mongoTemplate).updateFirst(any(Query.class), any(Update.class), eq(ApiKeyDocument.class));

        OpenApiPrincipal principal = OpenApiPrincipal.current(req).orElseThrow();
        assertThat(principal.keyId()).isEqualTo("apk_01");
        assertThat(principal.userId()).isEqualTo("usr_01");
        assertThat(principal.workspaceId()).isEqualTo("ws_01");
        assertThat(principal.effectivePlanTier()).isEqualTo("pro");
        assertThat(principal.scopes()).containsExactly("events:read", "radars:read");
    }

    private static ApiKeyDocument sampleKey(String status, Instant expiresAt, List<String> scopes) {
        return new ApiKeyDocument(
                "m1", "apk_01", "usr_01", "ws_01", "Test Key",
                "ph_live_a1b2c3d4", "ph_live_a1b2c3d4••••••••", SAMPLE_HASH,
                scopes, status, expiresAt, null, 0L, null, Instant.now(), "1.0"
        );
    }

    private static UserDocument sampleUser(String status) {
        return new UserDocument(
                "u1", "usr_01", "ws_01", "dev@example.com", "Dev", "hash",
                "user", "beta_free", List.of(), "rss_1", status, Instant.now(), Instant.now(), "1.0"
        );
    }
}
