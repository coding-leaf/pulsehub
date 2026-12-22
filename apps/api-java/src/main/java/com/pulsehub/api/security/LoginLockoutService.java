package com.pulsehub.api.security;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Per-account consecutive login failure tracker and temporary lockout guard.
 * Uses Redis ({@code pulse:auth:login_fail:{email}} and {@code pulse:auth:login_lock:{email}})
 * with a process-local TTL fallback when Redis is unreachable.
 */
@Service
public class LoginLockoutService {

    public static final int MAX_FAILED_ATTEMPTS = 5;
    public static final Duration FAILURE_WINDOW = Duration.ofMinutes(15);
    public static final Duration LOCK_DURATION = Duration.ofMinutes(15);

    private static final Logger log = LoggerFactory.getLogger(LoginLockoutService.class);
    private static final String FAIL_PREFIX = "pulse:auth:login_fail:";
    private static final String LOCK_PREFIX = "pulse:auth:login_lock:";

    private final StringRedisTemplate redisTemplate;
    private final ConcurrentHashMap<String, LocalFailureCounter> localFailures = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Instant> localLocks = new ConcurrentHashMap<>();

    public LoginLockoutService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public void checkNotLocked(String rawEmail) {
        String email = normalizeEmail(rawEmail);
        if (email.isBlank()) {
            return;
        }
        if (isLocked(email)) {
            throw new PulseHubException(
                    ErrorCode.RATE_LIMITED,
                    "account temporarily locked due to too many failed login attempts"
            );
        }
    }

    public boolean isLocked(String rawEmail) {
        String email = normalizeEmail(rawEmail);
        if (email.isBlank()) {
            return false;
        }
        Instant now = Instant.now();
        Instant localExpiry = localLocks.get(email);
        if (localExpiry != null) {
            if (localExpiry.isAfter(now)) {
                return true;
            }
            localLocks.remove(email, localExpiry);
        }
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(LOCK_PREFIX + email));
        } catch (Exception ex) {
            log.warn("Redis unavailable while checking login lock for email={}: {}", email, ex.getMessage());
            return false;
        }
    }

    public void recordFailure(String rawEmail) {
        String email = normalizeEmail(rawEmail);
        if (email.isBlank()) {
            return;
        }
        String failKey = FAIL_PREFIX + email;
        String lockKey = LOCK_PREFIX + email;
        try {
            Long attempts = redisTemplate.opsForValue().increment(failKey);
            if (attempts == null) {
                recordFailureLocally(email);
                return;
            }
            if (attempts == 1L) {
                redisTemplate.expire(failKey, FAILURE_WINDOW);
            }
            if (attempts >= MAX_FAILED_ATTEMPTS) {
                redisTemplate.opsForValue().set(lockKey, "1", LOCK_DURATION);
                redisTemplate.delete(failKey);
            }
            localFailures.remove(email);
        } catch (Exception ex) {
            log.warn("Redis unavailable while recording login failure for email={}; using local fallback: {}",
                    email, ex.getMessage());
            recordFailureLocally(email);
        }
    }

    public void clearFailures(String rawEmail) {
        String email = normalizeEmail(rawEmail);
        if (email.isBlank()) {
            return;
        }
        localFailures.remove(email);
        localLocks.remove(email);
        try {
            redisTemplate.delete(FAIL_PREFIX + email);
            redisTemplate.delete(LOCK_PREFIX + email);
        } catch (Exception ex) {
            log.warn("Redis unavailable while clearing login failures for email={}: {}", email, ex.getMessage());
        }
    }

    private void recordFailureLocally(String email) {
        Instant now = Instant.now();
        LocalFailureCounter updated = localFailures.compute(email, (ignored, current) -> {
            if (current == null || !current.expiresAt().isAfter(now)) {
                return new LocalFailureCounter(1, now.plus(FAILURE_WINDOW));
            }
            return new LocalFailureCounter(current.attempts() + 1, current.expiresAt());
        });
        if (updated != null && updated.attempts() >= MAX_FAILED_ATTEMPTS) {
            localLocks.put(email, now.plus(LOCK_DURATION));
            localFailures.remove(email);
        }
        pruneLocalMapsIfNeeded(now);
    }

    private void pruneLocalMapsIfNeeded(Instant now) {
        if (localFailures.size() > 2000) {
            localFailures.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
        }
        if (localLocks.size() > 2000) {
            localLocks.entrySet().removeIf(entry -> !entry.getValue().isAfter(now));
        }
    }

    private static String normalizeEmail(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    private record LocalFailureCounter(int attempts, Instant expiresAt) {
    }
}
