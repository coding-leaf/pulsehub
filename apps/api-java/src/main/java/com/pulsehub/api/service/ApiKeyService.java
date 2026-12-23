package com.pulsehub.api.service;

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
import com.pulsehub.api.repository.ApiKeyRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Manages Scoped OpenAPI Key lifecycle with SHA-256-only persistence and plan-based caps.
 */
@Service
public class ApiKeyService {

    public static final String KEY_PREFIX_HEADER = "ph_live_";
    public static final String MASK_SUFFIX = "••••••••";
    public static final List<String> AVAILABLE_SCOPES = List.of(
            "events:read",
            "channels:read",
            "radars:read"
    );
    public static final int MAX_ACTIVE_KEYS_FREE = 2;
    public static final int MAX_ACTIVE_KEYS_PRO = 10;

    private static final Set<String> VALID_SCOPES = Set.copyOf(AVAILABLE_SCOPES);
    private static final int MIN_EXPIRES_DAYS = 1;
    private static final int MAX_EXPIRES_DAYS = 3650;
    private static final int MAX_NAME_LENGTH = 64;

    private final ApiKeyRepository apiKeyRepository;
    private final UserRepository userRepository;
    private final EffectivePlanService effectivePlanService;
    private final QuotaService quotaService;
    private final MongoTemplate mongoTemplate;
    private final SecureRandom secureRandom = new SecureRandom();

    public ApiKeyService(
            ApiKeyRepository apiKeyRepository,
            UserRepository userRepository,
            EffectivePlanService effectivePlanService,
            QuotaService quotaService,
            MongoTemplate mongoTemplate
    ) {
        this.apiKeyRepository = apiKeyRepository;
        this.userRepository = userRepository;
        this.effectivePlanService = effectivePlanService;
        this.quotaService = quotaService;
        this.mongoTemplate = mongoTemplate;
    }

    public ApiKeyListResponse listApiKeys(AuthenticatedUser user) {
        String effectivePlanTier = resolvePlanTier(user);
        int maxActiveKeys = maxActiveKeysForPlan(effectivePlanTier);
        List<ApiKeyDocument> docs = apiKeyRepository.findByUserIdOrderByCreatedAtDesc(user.userId());
        List<ApiKeyItemDto> items = docs.stream()
                .map(ApiKeyService::toItemDto)
                .toList();
        int activeKeyCount = (int) docs.stream()
                .filter(ApiKeyDocument::isActive)
                .count();

        int dailyQuotaUsed = 0;
        int dailyQuotaLimit = quotaService.resolveLimit(effectivePlanTier, QuotaMetric.API_REQUESTS);
        List<QuotaItemResponse> quotas = quotaService.getTodayQuotas(user.userId(), effectivePlanTier);
        if (quotas != null) {
            for (QuotaItemResponse quota : quotas) {
                if (QuotaMetric.API_REQUESTS.key().equals(quota.metric())) {
                    dailyQuotaUsed = quota.used();
                    dailyQuotaLimit = quota.limit();
                    break;
                }
            }
        }

        return new ApiKeyListResponse(
                activeKeyCount,
                maxActiveKeys,
                effectivePlanTier,
                dailyQuotaUsed,
                dailyQuotaLimit,
                AVAILABLE_SCOPES,
                items
        );
    }

    public CreateApiKeyResponse createApiKey(AuthenticatedUser user, CreateApiKeyRequest request) {
        if (request == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "request body is required");
        }
        String name = normalizeName(request.name());
        List<String> scopes = normalizeAndValidateScopes(request.scopes());
        Integer expiresInDays = request.expiresInDays();
        if (expiresInDays != null && (expiresInDays < MIN_EXPIRES_DAYS || expiresInDays > MAX_EXPIRES_DAYS)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "expires_in_days must be between 1 and 3650");
        }

        String effectivePlanTier = resolvePlanTier(user);
        int maxActiveKeys = maxActiveKeysForPlan(effectivePlanTier);
        long activeCount = apiKeyRepository.countByUserIdAndStatus(user.userId(), ApiKeyDocument.STATUS_ACTIVE);
        if (activeCount >= maxActiveKeys) {
            throw new PulseHubException(
                    ErrorCode.QUOTA_EXCEEDED,
                    "active api key limit reached (" + maxActiveKeys + ")"
            );
        }

        String workspaceId = resolveWorkspaceId(user);
        Instant now = Instant.now();
        Instant expiresAt = expiresInDays != null ? now.plus(Duration.ofDays(expiresInDays)) : null;

        String keyId = "apk_" + randomHex(6);
        String prefixHex = randomHex(4);
        String secretHex = randomHex(16);
        String rawKey = KEY_PREFIX_HEADER + prefixHex + "_" + secretHex;
        String keyPrefix = KEY_PREFIX_HEADER + prefixHex;
        String keyMasked = keyPrefix + MASK_SUFFIX;
        String keyHash = hashKey(rawKey);

        ApiKeyDocument doc = new ApiKeyDocument(
                null,
                keyId,
                user.userId(),
                workspaceId,
                name,
                keyPrefix,
                keyMasked,
                keyHash,
                scopes,
                ApiKeyDocument.STATUS_ACTIVE,
                expiresAt,
                null,
                0L,
                null,
                now,
                ApiKeyDocument.CURRENT_SCHEMA_VERSION
        );
        ApiKeyDocument saved = apiKeyRepository.save(doc);
        return new CreateApiKeyResponse(rawKey, toItemDto(saved));
    }

    public ApiKeyItemDto revokeApiKey(AuthenticatedUser user, String keyId) {
        if (keyId == null || keyId.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "key_id is required");
        }
        String normalizedKeyId = keyId.trim();
        ApiKeyDocument existing = apiKeyRepository.findByKeyIdAndUserId(normalizedKeyId, user.userId())
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "api key not found"));
        if (ApiKeyDocument.STATUS_REVOKED.equals(existing.status())) {
            return toItemDto(existing);
        }

        Instant now = Instant.now();
        Query activeQuery = Query.query(Criteria.where("key_id").is(normalizedKeyId)
                .and("user_id").is(user.userId())
                .and("status").is(ApiKeyDocument.STATUS_ACTIVE));
        Update revokeUpdate = new Update()
                .set("status", ApiKeyDocument.STATUS_REVOKED)
                .set("revoked_at", now);

        ApiKeyDocument revoked = mongoTemplate.findAndModify(
                activeQuery,
                revokeUpdate,
                FindAndModifyOptions.options().returnNew(true),
                ApiKeyDocument.class
        );
        if (revoked != null) {
            return toItemDto(revoked);
        }

        return apiKeyRepository.findByKeyIdAndUserId(normalizedKeyId, user.userId())
                .map(ApiKeyService::toItemDto)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "api key not found"));
    }

    public static int maxActiveKeysForPlan(String planTier) {
        return EffectivePlanService.PLAN_PRO.equalsIgnoreCase(planTier)
                ? MAX_ACTIVE_KEYS_PRO
                : MAX_ACTIVE_KEYS_FREE;
    }

    public static String hashKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new IllegalArgumentException("rawKey must not be blank");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(rawKey.trim().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    static ApiKeyItemDto toItemDto(ApiKeyDocument doc) {
        List<String> scopes = doc.scopes() != null ? List.copyOf(doc.scopes()) : List.of();
        return new ApiKeyItemDto(
                doc.keyId(),
                doc.name(),
                doc.keyPrefix(),
                doc.keyMasked(),
                scopes,
                doc.status(),
                doc.expiresAt(),
                doc.lastUsedAt(),
                doc.requestCount(),
                doc.revokedAt(),
                doc.createdAt()
        );
    }

    private String resolvePlanTier(AuthenticatedUser user) {
        if (effectivePlanService == null) {
            return EffectivePlanService.PLAN_PRO.equalsIgnoreCase(user.planTier())
                    ? EffectivePlanService.PLAN_PRO
                    : EffectivePlanService.PLAN_FREE;
        }
        return effectivePlanService.resolvePlanTier(user.userId(), user.planTier());
    }

    private String resolveWorkspaceId(AuthenticatedUser user) {
        if (userRepository == null) {
            return user.userId();
        }
        return userRepository.findByUserId(user.userId())
                .map(UserDocument::workspaceId)
                .filter(id -> id != null && !id.isBlank())
                .orElse(user.userId());
    }

    private String randomHex(int byteLength) {
        byte[] bytes = new byte[byteLength];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static String normalizeName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "name is required");
        }
        String trimmed = rawName.trim();
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "name must not exceed 64 characters");
        }
        return trimmed;
    }

    private static List<String> normalizeAndValidateScopes(List<String> rawScopes) {
        if (rawScopes == null || rawScopes.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "at least one valid scope is required");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String raw : rawScopes) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String scope = raw.trim();
            if (!VALID_SCOPES.contains(scope)) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid api scope: " + scope);
            }
            normalized.add(scope);
        }
        if (normalized.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "at least one valid scope is required");
        }
        return new ArrayList<>(normalized);
    }
}
