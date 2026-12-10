package com.pulsehub.api.security;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.repository.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Validates and revokes JWT sessions using per-token {@code jti} denylists
 * and user-level {@code token_version} checks backed by Redis ({@link StringRedisTemplate}),
 * MongoDB {@link UserRepository} fallback, and process-local TTL maps.
 */
@Service
public class AuthSessionService {

    private static final Logger log = LoggerFactory.getLogger(AuthSessionService.class);
    private static final String REVOKED_JTI_PREFIX = "pulse:auth:revoked_jti:";
    private static final String TOKEN_VERSION_PREFIX = "pulse:auth:tv:";
    private static final Duration TOKEN_VERSION_CACHE_TTL = Duration.ofSeconds(300);
    private static final long MIN_REVOKED_TTL_SECONDS = 60L;

    private final UserRepository userRepository;
    private final StringRedisTemplate redisTemplate;
    private final ConcurrentHashMap<String, Instant> localRevokedJtis = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CachedTokenVersion> localTokenVersions = new ConcurrentHashMap<>();

    public AuthSessionService(UserRepository userRepository, StringRedisTemplate redisTemplate) {
        this.userRepository = userRepository;
        this.redisTemplate = redisTemplate;
    }

    public boolean isSessionValid(AuthenticatedUser user) {
        if (user == null || user.userId() == null || user.userId().isBlank()) {
            return false;
        }
        if (isTokenRevoked(user.tokenId())) {
            return false;
        }

        Long currentVersion = resolveCurrentTokenVersion(user.userId());
        if (currentVersion == null) {
            return false;
        }
        return user.tokenVersion() >= currentVersion;
    }

    public void revokeToken(AuthenticatedUser user) {
        if (user == null || user.tokenId() == null || user.tokenId().isBlank()) {
            return;
        }
        String jti = user.tokenId().trim();
        long ttlSeconds = MIN_REVOKED_TTL_SECONDS;
        if (user.expiresAt() != null) {
            long remaining = Duration.between(Instant.now(), user.expiresAt()).getSeconds();
            ttlSeconds = Math.max(MIN_REVOKED_TTL_SECONDS, remaining);
        }

        Instant expiresAt = Instant.now().plusSeconds(ttlSeconds);
        localRevokedJtis.put(jti, expiresAt);
        pruneLocalRevokedIfNeeded();

        try {
            redisTemplate.opsForValue().set(REVOKED_JTI_PREFIX + jti, "1", Duration.ofSeconds(ttlSeconds));
        } catch (Exception ex) {
            log.warn("Redis unavailable while revoking jti={}; stored in local fallback: {}", jti, ex.getMessage());
        }
    }

    public long bumpTokenVersion(String userId) {
        UserDocument existing = userRepository.findByUserId(userId)
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "account unavailable"));

        long nextVersion = existing.effectiveTokenVersion() + 1L;
        UserDocument updated = new UserDocument(
                existing.id(),
                existing.userId(),
                existing.workspaceId(),
                existing.email(),
                existing.displayName(),
                existing.passwordHash(),
                existing.role(),
                existing.planTier(),
                existing.preferredChannels(),
                existing.rssToken(),
                existing.status(),
                existing.createdAt(),
                Instant.now(),
                "0.7",
                existing.effectiveEmailVerified(),
                nextVersion,
                existing.passwordUpdatedAt()
        );
        userRepository.save(updated);
        cacheTokenVersion(userId, nextVersion);
        return nextVersion;
    }

    public void cacheTokenVersion(String userId, long tokenVersion) {
        long normalized = tokenVersion > 0L ? tokenVersion : 1L;
        Instant expiresAt = Instant.now().plus(TOKEN_VERSION_CACHE_TTL);
        localTokenVersions.put(userId, new CachedTokenVersion(normalized, expiresAt));
        try {
            redisTemplate.opsForValue().set(
                    TOKEN_VERSION_PREFIX + userId,
                    String.valueOf(normalized),
                    TOKEN_VERSION_CACHE_TTL
            );
        } catch (Exception ex) {
            log.warn("Redis unavailable while caching token_version for user_id={}: {}", userId, ex.getMessage());
        }
    }

    private boolean isTokenRevoked(String tokenId) {
        if (tokenId == null || tokenId.isBlank()) {
            return false;
        }
        String jti = tokenId.trim();
        Instant now = Instant.now();
        Instant localExpiry = localRevokedJtis.get(jti);
        if (localExpiry != null) {
            if (localExpiry.isAfter(now)) {
                return true;
            }
            localRevokedJtis.remove(jti, localExpiry);
        }
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(REVOKED_JTI_PREFIX + jti));
        } catch (Exception ex) {
            log.warn("Redis unavailable while checking revoked jti={}: {}", jti, ex.getMessage());
            return false;
        }
    }

    private Long resolveCurrentTokenVersion(String userId) {
        Long redisVersion = readTokenVersionFromRedis(userId);
        if (redisVersion != null) {
            Long localVersion = readLocalTokenVersion(userId);
            if (localVersion != null && localVersion > redisVersion) {
                return localVersion;
            }
            return redisVersion;
        }

        Optional<UserDocument> userOpt = userRepository.findByUserId(userId)
                .filter(u -> "active".equals(u.status()));
        if (userOpt.isEmpty()) {
            return null;
        }
        long dbVersion = userOpt.get().effectiveTokenVersion();
        cacheTokenVersion(userId, dbVersion);
        return dbVersion;
    }

    private Long readTokenVersionFromRedis(String userId) {
        try {
            String raw = redisTemplate.opsForValue().get(TOKEN_VERSION_PREFIX + userId);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            long parsed = Long.parseLong(raw.trim());
            return parsed > 0L ? parsed : null;
        } catch (Exception ex) {
            log.warn("Redis unavailable while reading token_version for user_id={}: {}", userId, ex.getMessage());
            return null;
        }
    }

    private Long readLocalTokenVersion(String userId) {
        CachedTokenVersion cached = localTokenVersions.get(userId);
        if (cached == null) {
            return null;
        }
        if (cached.expiresAt().isAfter(Instant.now())) {
            return cached.version();
        }
        localTokenVersions.remove(userId, cached);
        return null;
    }

    private void pruneLocalRevokedIfNeeded() {
        if (localRevokedJtis.size() <= 1000) {
            return;
        }
        Instant now = Instant.now();
        localRevokedJtis.entrySet().removeIf(entry -> !entry.getValue().isAfter(now));
    }

    private record CachedTokenVersion(long version, Instant expiresAt) {
    }
}
