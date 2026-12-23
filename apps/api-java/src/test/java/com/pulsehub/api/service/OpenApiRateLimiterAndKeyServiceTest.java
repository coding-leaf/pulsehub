package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.ApiKeyItemDto;
import com.pulsehub.api.api.dto.ApiKeyListResponse;
import com.pulsehub.api.api.dto.CreateApiKeyRequest;
import com.pulsehub.api.api.dto.CreateApiKeyResponse;
import com.pulsehub.api.api.dto.QuotaItemResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.ApiKeyDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.RateLimitPolicy;
import com.pulsehub.api.ratelimit.RateLimitResult;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.ApiKeyRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class OpenApiRateLimiterAndKeyServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void slidingWindowCheckAndConsumeReturnsExactRemainingAndResetFromLuaAndFallback() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        SlidingWindowRateLimiter limiter = new SlidingWindowRateLimiter(redisTemplate);
        long nowMs = System.currentTimeMillis();

        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenReturn(List.of(1L, 1L, nowMs))
                .thenReturn(List.of(0L, 60L, nowMs));

        RateLimitResult allowed = limiter.checkAndConsume(RateLimitPolicies.OPEN_API, "apk_1");
        assertThat(allowed.allowed()).isTrue();
        assertThat(allowed.limit()).isEqualTo(60);
        assertThat(allowed.remaining()).isEqualTo(59);
        assertThat(allowed.resetEpochSeconds()).isGreaterThanOrEqualTo(nowMs / 1000L);

        RateLimitResult denied = limiter.checkAndConsume(RateLimitPolicies.OPEN_API, "apk_1");
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.limit()).isEqualTo(60);
        assertThat(denied.remaining()).isZero();
        assertThat(denied.resetEpochSeconds()).isGreaterThanOrEqualTo((nowMs + 59_000L) / 1000L);

        // Local fallback when Redis fails
        RateLimitPolicy tiny = new RateLimitPolicy("open_api_tiny", 2, Duration.ofSeconds(60));
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        RateLimitResult f1 = limiter.checkAndConsume(tiny, "apk_fb");
        RateLimitResult f2 = limiter.checkAndConsume(tiny, "apk_fb");
        RateLimitResult f3 = limiter.checkAndConsume(tiny, "apk_fb");

        assertThat(f1.allowed()).isTrue();
        assertThat(f1.remaining()).isEqualTo(1);
        assertThat(f2.allowed()).isTrue();
        assertThat(f2.remaining()).isZero();
        assertThat(f3.allowed()).isFalse();
        assertThat(f3.remaining()).isZero();
        assertThat(f3.resetEpochSeconds()).isGreaterThanOrEqualTo(System.currentTimeMillis() / 1000L);
    }

    @Test
    void createApiKeyPersistsOnlySha256HashAndReturnsPlaintextOnce() {
        ApiKeyRepository apiKeyRepo = mock(ApiKeyRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        EffectivePlanService planService = mock(EffectivePlanService.class);
        QuotaService quotaService = mock(QuotaService.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);

        ApiKeyService service = new ApiKeyService(apiKeyRepo, userRepo, planService, quotaService, mongoTemplate);
        AuthenticatedUser user = new AuthenticatedUser("usr_01", "dev@example.com", "user", "beta_free");

        when(planService.resolvePlanTier("usr_01", "beta_free")).thenReturn("beta_free");
        when(apiKeyRepo.countByUserIdAndStatus("usr_01", ApiKeyDocument.STATUS_ACTIVE)).thenReturn(0L);
        when(userRepo.findByUserId("usr_01")).thenReturn(Optional.of(new UserDocument(
                "m1", "usr_01", "ws_01", "dev@example.com", "Dev", "hash",
                "user", "beta_free", List.of(), "rss_1", "active", Instant.now(), Instant.now(), "1.0"
        )));
        when(apiKeyRepo.save(any(ApiKeyDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        CreateApiKeyResponse resp = service.createApiKey(
                user,
                new CreateApiKeyRequest("BI 看板", List.of("events:read", "channels:read", "events:read"), 90)
        );

        assertThat(resp.apiKey()).matches("^ph_live_[0-9a-f]{8}_[0-9a-f]{32}$");
        assertThat(resp.item().keyMasked()).isEqualTo(resp.item().keyPrefix() + "••••••••");
        assertThat(resp.item().scopes()).containsExactly("events:read", "channels:read");
        assertThat(resp.item().status()).isEqualTo("active");
        assertThat(resp.item().expiresAt()).isNotNull();

        ArgumentCaptor<ApiKeyDocument> captor = ArgumentCaptor.forClass(ApiKeyDocument.class);
        verify(apiKeyRepo).save(captor.capture());
        ApiKeyDocument saved = captor.getValue();
        assertThat(saved.keyHash()).isEqualTo(ApiKeyService.hashKey(resp.apiKey()));
        assertThat(saved.keyHash()).doesNotContain(resp.apiKey());
        assertThat(saved.workspaceId()).isEqualTo("ws_01");
        assertThat(saved.keyMasked()).doesNotContain(resp.apiKey().substring(17));
        assertThat(saved.requestCount()).isZero();
    }

    @Test
    void enforcesPlanBasedActiveKeyCapsAndScopeValidation() {
        ApiKeyRepository apiKeyRepo = mock(ApiKeyRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        EffectivePlanService planService = mock(EffectivePlanService.class);
        QuotaService quotaService = mock(QuotaService.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);

        ApiKeyService service = new ApiKeyService(apiKeyRepo, userRepo, planService, quotaService, mongoTemplate);
        AuthenticatedUser user = new AuthenticatedUser("usr_01", "dev@example.com", "user", "beta_free");

        when(planService.resolvePlanTier("usr_01", "beta_free")).thenReturn("beta_free");
        when(apiKeyRepo.countByUserIdAndStatus("usr_01", ApiKeyDocument.STATUS_ACTIVE)).thenReturn(2L);

        assertThatThrownBy(() -> service.createApiKey(
                user, new CreateApiKeyRequest("Third Free Key", List.of("events:read"), null)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.QUOTA_EXCEEDED);

        when(planService.resolvePlanTier("usr_01", "beta_free")).thenReturn("pro");
        when(apiKeyRepo.countByUserIdAndStatus("usr_01", ApiKeyDocument.STATUS_ACTIVE)).thenReturn(2L);
        when(apiKeyRepo.save(any(ApiKeyDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        CreateApiKeyResponse proCreated = service.createApiKey(
                user, new CreateApiKeyRequest("Pro Key 3", List.of("radars:read"), 30));
        assertThat(proCreated.item().name()).isEqualTo("Pro Key 3");

        when(apiKeyRepo.countByUserIdAndStatus("usr_01", ApiKeyDocument.STATUS_ACTIVE)).thenReturn(10L);
        assertThatThrownBy(() -> service.createApiKey(
                user, new CreateApiKeyRequest("Pro Key 11", List.of("radars:read"), 30)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.QUOTA_EXCEEDED);

        assertThatThrownBy(() -> service.createApiKey(
                user, new CreateApiKeyRequest("Bad Scope", List.of("admin:write"), 30)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void listsKeysWithDailyApiRequestsQuotaAndRevokesOwnedKey() {
        ApiKeyRepository apiKeyRepo = mock(ApiKeyRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        EffectivePlanService planService = mock(EffectivePlanService.class);
        QuotaService quotaService = mock(QuotaService.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);

        ApiKeyService service = new ApiKeyService(apiKeyRepo, userRepo, planService, quotaService, mongoTemplate);
        AuthenticatedUser user = new AuthenticatedUser("usr_01", "dev@example.com", "user", "beta_free");
        Instant now = Instant.parse("2026-12-23T08:00:00Z");

        ApiKeyDocument active = new ApiKeyDocument(
                "m1", "apk_01", "usr_01", "ws_01", "Primary", "ph_live_11223344",
                "ph_live_11223344••••••••", "hash1", List.of("events:read"),
                ApiKeyDocument.STATUS_ACTIVE, null, now, 12L, null, now, "1.0"
        );
        when(planService.resolvePlanTier("usr_01", "beta_free")).thenReturn("beta_free");
        when(apiKeyRepo.findByUserIdOrderByCreatedAtDesc("usr_01")).thenReturn(List.of(active));
        when(quotaService.resolveLimit("beta_free", QuotaMetric.API_REQUESTS)).thenReturn(500);
        when(quotaService.getTodayQuotas("usr_01", "beta_free")).thenReturn(List.of(
                new QuotaItemResponse("api_requests", 12, 500, "2026-12-23")
        ));

        ApiKeyListResponse list = service.listApiKeys(user);
        assertThat(list.activeKeyCount()).isEqualTo(1);
        assertThat(list.maxActiveKeys()).isEqualTo(2);
        assertThat(list.effectivePlanTier()).isEqualTo("beta_free");
        assertThat(list.dailyQuotaUsed()).isEqualTo(12);
        assertThat(list.dailyQuotaLimit()).isEqualTo(500);
        assertThat(list.availableScopes()).containsExactly("events:read", "channels:read", "radars:read");

        when(apiKeyRepo.findByKeyIdAndUserId("apk_01", "usr_01")).thenReturn(Optional.of(active));
        ApiKeyDocument revokedDoc = new ApiKeyDocument(
                "m1", "apk_01", "usr_01", "ws_01", "Primary", "ph_live_11223344",
                "ph_live_11223344••••••••", "hash1", List.of("events:read"),
                ApiKeyDocument.STATUS_REVOKED, null, now, 12L, now, now, "1.0"
        );
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(ApiKeyDocument.class)))
                .thenReturn(revokedDoc);

        ApiKeyItemDto revoked = service.revokeApiKey(user, "apk_01");
        assertThat(revoked.status()).isEqualTo("revoked");
        assertThat(revoked.revokedAt()).isEqualTo(now);

        when(apiKeyRepo.findByKeyIdAndUserId("apk_other", "usr_01")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.revokeApiKey(user, "apk_other"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_FOUND);
    }
}
