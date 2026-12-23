package com.pulsehub.api.security;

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
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Isolated authentication, scope, sliding-window rate-limit, and daily quota interceptor
 * exclusively for {@code /api/v1/open/**}. Accepts ONLY {@code X-API-Key} and rejects JWTs.
 */
@Component
public class OpenApiAuthInterceptor implements HandlerInterceptor {

    public static final String API_KEY_HEADER = "X-API-Key";
    public static final String HEADER_RATE_LIMIT_LIMIT = "X-RateLimit-Limit";
    public static final String HEADER_RATE_LIMIT_REMAINING = "X-RateLimit-Remaining";
    public static final String HEADER_RATE_LIMIT_RESET = "X-RateLimit-Reset";
    public static final String HEADER_QUOTA_LIMIT = "X-Quota-Limit";
    public static final String HEADER_QUOTA_REMAINING = "X-Quota-Remaining";
    public static final String HEADER_QUOTA_RESET = "X-Quota-Reset";
    public static final String HEADER_RETRY_AFTER = "Retry-After";

    private static final Logger log = LoggerFactory.getLogger(OpenApiAuthInterceptor.class);

    private final ObjectProvider<ApiKeyRepository> apiKeyRepositoryProvider;
    private final ObjectProvider<UserRepository> userRepositoryProvider;
    private final ObjectProvider<EffectivePlanService> effectivePlanServiceProvider;
    private final ObjectProvider<SlidingWindowRateLimiter> rateLimiterProvider;
    private final ObjectProvider<QuotaService> quotaServiceProvider;
    private final ObjectProvider<MongoTemplate> mongoTemplateProvider;

    private final ApiKeyRepository directApiKeyRepository;
    private final UserRepository directUserRepository;
    private final EffectivePlanService directEffectivePlanService;
    private final SlidingWindowRateLimiter directRateLimiter;
    private final QuotaService directQuotaService;
    private final MongoTemplate directMongoTemplate;

    @Autowired
    public OpenApiAuthInterceptor(
            ObjectProvider<ApiKeyRepository> apiKeyRepositoryProvider,
            ObjectProvider<UserRepository> userRepositoryProvider,
            ObjectProvider<EffectivePlanService> effectivePlanServiceProvider,
            ObjectProvider<SlidingWindowRateLimiter> rateLimiterProvider,
            ObjectProvider<QuotaService> quotaServiceProvider,
            ObjectProvider<MongoTemplate> mongoTemplateProvider
    ) {
        this.apiKeyRepositoryProvider = apiKeyRepositoryProvider;
        this.userRepositoryProvider = userRepositoryProvider;
        this.effectivePlanServiceProvider = effectivePlanServiceProvider;
        this.rateLimiterProvider = rateLimiterProvider;
        this.quotaServiceProvider = quotaServiceProvider;
        this.mongoTemplateProvider = mongoTemplateProvider;
        this.directApiKeyRepository = null;
        this.directUserRepository = null;
        this.directEffectivePlanService = null;
        this.directRateLimiter = null;
        this.directQuotaService = null;
        this.directMongoTemplate = null;
    }

    public OpenApiAuthInterceptor(
            ApiKeyRepository apiKeyRepository,
            UserRepository userRepository,
            EffectivePlanService effectivePlanService,
            SlidingWindowRateLimiter rateLimiter,
            QuotaService quotaService,
            MongoTemplate mongoTemplate
    ) {
        this.apiKeyRepositoryProvider = null;
        this.userRepositoryProvider = null;
        this.effectivePlanServiceProvider = null;
        this.rateLimiterProvider = null;
        this.quotaServiceProvider = null;
        this.mongoTemplateProvider = null;
        this.directApiKeyRepository = apiKeyRepository;
        this.directUserRepository = userRepository;
        this.directEffectivePlanService = effectivePlanService;
        this.directRateLimiter = rateLimiter;
        this.directQuotaService = quotaService;
        this.directMongoTemplate = mongoTemplate;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        String rawKey = extractApiKey(request);
        ApiKeyRepository apiKeyRepository = resolve(directApiKeyRepository, apiKeyRepositoryProvider);
        UserRepository userRepository = resolve(directUserRepository, userRepositoryProvider);
        EffectivePlanService effectivePlanService = resolve(directEffectivePlanService, effectivePlanServiceProvider);
        SlidingWindowRateLimiter rateLimiter = resolve(directRateLimiter, rateLimiterProvider);
        QuotaService quotaService = resolve(directQuotaService, quotaServiceProvider);
        MongoTemplate mongoTemplate = resolve(directMongoTemplate, mongoTemplateProvider);

        if (apiKeyRepository == null || userRepository == null || effectivePlanService == null
                || rateLimiter == null || quotaService == null) {
            throw new PulseHubException(ErrorCode.UNAUTHORIZED, "open api authentication provider unavailable");
        }

        String keyHash = ApiKeyService.hashKey(rawKey);
        ApiKeyDocument keyDoc = apiKeyRepository.findByKeyHash(keyHash)
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "invalid api key"));

        if (!keyDoc.isActive()) {
            throw new PulseHubException(ErrorCode.UNAUTHORIZED, "api key has been revoked");
        }

        Instant now = Instant.now();
        if (keyDoc.isExpiredAt(now)) {
            throw new PulseHubException(ErrorCode.UNAUTHORIZED, "api key has expired");
        }

        UserDocument user = userRepository.findByUserId(keyDoc.userId())
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "api key owner unavailable"));
        if (!"active".equalsIgnoreCase(user.status())) {
            throw new PulseHubException(ErrorCode.UNAUTHORIZED, "api key owner account is inactive");
        }

        RequireApiScope requireScope = resolveRequireApiScope(handlerMethod);
        List<String> grantedScopes = keyDoc.scopes() != null ? List.copyOf(keyDoc.scopes()) : List.of();
        if (requireScope != null && !grantedScopes.contains(requireScope.value())) {
            throw new PulseHubException(
                    ErrorCode.FORBIDDEN,
                    "missing required api scope: " + requireScope.value()
            );
        }

        RateLimitResult rateLimitResult = rateLimiter.checkAndConsume(RateLimitPolicies.OPEN_API, keyDoc.keyId());
        writeRateLimitHeaders(response, rateLimitResult);
        if (!rateLimitResult.allowed()) {
            long retryAfter = Math.max(1L, rateLimitResult.resetEpochSeconds() - now.getEpochSecond());
            response.setHeader(HEADER_RETRY_AFTER, String.valueOf(retryAfter));
            throw new PulseHubException(ErrorCode.RATE_LIMITED, "open api rate limit exceeded");
        }

        String effectivePlanTier = effectivePlanService.resolvePlanTier(user.userId(), user.planTier());
        int quotaLimit = quotaService.resolveLimit(effectivePlanTier, QuotaMetric.API_REQUESTS);
        long quotaResetEpoch = nextUtcMidnightEpochSeconds(now);
        QuotaUsageDocument usage;
        try {
            usage = quotaService.consume(user.userId(), effectivePlanTier, QuotaMetric.API_REQUESTS);
        } catch (PulseHubException ex) {
            if (ex.getErrorCode() == ErrorCode.QUOTA_EXCEEDED) {
                writeQuotaHeaders(response, quotaLimit, 0, quotaResetEpoch);
            }
            throw ex;
        }
        int effectiveLimit = usage != null ? usage.limit() : quotaLimit;
        int remainingQuota = usage != null ? Math.max(0, effectiveLimit - usage.used()) : Math.max(0, quotaLimit - 1);
        writeQuotaHeaders(response, effectiveLimit, remainingQuota, quotaResetEpoch);

        incrementUsage(mongoTemplate, keyDoc.keyId(), now);

        String workspaceId = (keyDoc.workspaceId() != null && !keyDoc.workspaceId().isBlank())
                ? keyDoc.workspaceId()
                : user.userId();
        OpenApiPrincipal.setCurrent(
                request,
                new OpenApiPrincipal(keyDoc.keyId(), user.userId(), workspaceId, effectivePlanTier, grantedScopes)
        );
        return true;
    }

    private static <T> T resolve(T direct, ObjectProvider<T> provider) {
        if (direct != null) {
            return direct;
        }
        return provider != null ? provider.getIfAvailable() : null;
    }

    private void incrementUsage(MongoTemplate mongoTemplate, String keyId, Instant now) {
        if (mongoTemplate == null || keyId == null || keyId.isBlank()) {
            return;
        }
        try {
            mongoTemplate.updateFirst(
                    Query.query(Criteria.where("key_id").is(keyId)),
                    new Update().inc("request_count", 1L).set("last_used_at", now),
                    ApiKeyDocument.class
            );
        } catch (Exception ex) {
            log.warn("Failed to increment api_keys usage for key_id={}: {}", keyId, ex.getMessage());
        }
    }

    private static String extractApiKey(HttpServletRequest request) {
        String raw = request.getHeader(API_KEY_HEADER);
        if (raw == null || raw.isBlank()) {
            throw new PulseHubException(ErrorCode.UNAUTHORIZED, "missing X-API-Key header");
        }
        String trimmed = raw.trim();
        if (!trimmed.startsWith(ApiKeyService.KEY_PREFIX_HEADER)) {
            throw new PulseHubException(ErrorCode.UNAUTHORIZED, "invalid X-API-Key format");
        }
        return trimmed;
    }

    private static RequireApiScope resolveRequireApiScope(HandlerMethod handlerMethod) {
        RequireApiScope onMethod = handlerMethod.getMethodAnnotation(RequireApiScope.class);
        if (onMethod != null) {
            return onMethod;
        }
        return handlerMethod.getBeanType().getAnnotation(RequireApiScope.class);
    }

    private static void writeRateLimitHeaders(HttpServletResponse response, RateLimitResult result) {
        response.setHeader(HEADER_RATE_LIMIT_LIMIT, String.valueOf(result.limit()));
        response.setHeader(HEADER_RATE_LIMIT_REMAINING, String.valueOf(result.remaining()));
        response.setHeader(HEADER_RATE_LIMIT_RESET, String.valueOf(result.resetEpochSeconds()));
    }

    private static void writeQuotaHeaders(HttpServletResponse response, int limit, int remaining, long resetEpoch) {
        response.setHeader(HEADER_QUOTA_LIMIT, String.valueOf(limit));
        response.setHeader(HEADER_QUOTA_REMAINING, String.valueOf(remaining));
        response.setHeader(HEADER_QUOTA_RESET, String.valueOf(resetEpoch));
    }

    private static long nextUtcMidnightEpochSeconds(Instant now) {
        LocalDate utcToday = now.atZone(ZoneOffset.UTC).toLocalDate();
        return utcToday.plusDays(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
    }
}
