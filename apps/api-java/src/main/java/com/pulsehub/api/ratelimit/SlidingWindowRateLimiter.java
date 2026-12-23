package com.pulsehub.api.ratelimit;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Atomic Redis ZSET sliding-window rate limiter using {@code pulse:ratelimit:{scope}:{subject}}.
 * Falls back to an in-memory bounded window when Redis is temporarily unreachable.
 */
@Component
public class SlidingWindowRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(SlidingWindowRateLimiter.class);
    private static final String KEY_PREFIX = "pulse:ratelimit:";

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> SLIDING_WINDOW_SCRIPT = createScript();

    private final StringRedisTemplate redisTemplate;
    private final ConcurrentHashMap<String, Deque<Long>> localFallbackBuckets = new ConcurrentHashMap<>();

    public SlidingWindowRateLimiter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public void checkAllowed(RateLimitPolicy policy, String subject) {
        RateLimitResult result = checkAndConsume(policy, subject);
        if (!result.allowed()) {
            throw new PulseHubException(
                    ErrorCode.RATE_LIMITED,
                    "rate limit exceeded for " + policy.scope()
            );
        }
    }

    public RateLimitResult checkAndConsume(RateLimitPolicy policy, String subject) {
        String normalizedSubject = (subject == null || subject.isBlank()) ? "unknown" : subject.trim();
        String key = KEY_PREFIX + policy.scope() + ":" + normalizedSubject;
        long nowMs = System.currentTimeMillis();
        long windowMs = policy.window().toMillis();
        int limit = policy.limit();

        try {
            String member = nowMs + ":" + UUID.randomUUID().toString().substring(0, 8);
            Object rawResult = redisTemplate.execute(
                    SLIDING_WINDOW_SCRIPT,
                    List.of(key),
                    String.valueOf(nowMs),
                    String.valueOf(windowMs),
                    String.valueOf(limit),
                    member
            );
            return toRateLimitResult(rawResult, nowMs, windowMs, limit);
        } catch (Exception ex) {
            log.warn("Redis rate limiter unavailable for key={}; applying local fallback window: {}",
                    key, ex.getMessage());
            return allowLocally(key, nowMs, windowMs, limit);
        }
    }

    private RateLimitResult toRateLimitResult(Object rawResult, long nowMs, long windowMs, int limit) {
        if (rawResult == null) {
            return new RateLimitResult(true, limit, Math.max(0, limit - 1),
                    computeResetEpochSeconds(nowMs, windowMs, nowMs));
        }
        if (rawResult instanceof List<?> values && values.size() >= 3) {
            boolean allowed = toLong(values.get(0), 1L) != 0L;
            long count = Math.max(0L, toLong(values.get(1), allowed ? 1L : limit));
            long oldestMs = toLong(values.get(2), nowMs);
            int remaining = allowed ? Math.max(0, limit - (int) count) : 0;
            return new RateLimitResult(allowed, limit, remaining,
                    computeResetEpochSeconds(oldestMs, windowMs, nowMs));
        }
        if (rawResult instanceof Number numeric) {
            boolean allowed = numeric.longValue() == 1L;
            int remaining = allowed ? Math.max(0, limit - 1) : 0;
            return new RateLimitResult(allowed, limit, remaining,
                    computeResetEpochSeconds(nowMs, windowMs, nowMs));
        }
        return new RateLimitResult(true, limit, Math.max(0, limit - 1),
                computeResetEpochSeconds(nowMs, windowMs, nowMs));
    }

    private RateLimitResult allowLocally(String key, long nowMs, long windowMs, int limit) {
        long cutoff = nowMs - windowMs;
        Deque<Long> timestamps = localFallbackBuckets.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= limit) {
                long oldestMs = timestamps.peekFirst() != null ? timestamps.peekFirst() : nowMs;
                return new RateLimitResult(false, limit, 0,
                        computeResetEpochSeconds(oldestMs, windowMs, nowMs));
            }
            timestamps.addLast(nowMs);
            long oldestMs = timestamps.peekFirst() != null ? timestamps.peekFirst() : nowMs;
            int remaining = Math.max(0, limit - timestamps.size());
            return new RateLimitResult(true, limit, remaining,
                    computeResetEpochSeconds(oldestMs, windowMs, nowMs));
        }
    }

    private static long computeResetEpochSeconds(long oldestMs, long windowMs, long nowMs) {
        long resetMs = oldestMs + windowMs;
        long nowCeilingSeconds = (nowMs + 999L) / 1000L;
        long resetCeilingSeconds = (resetMs + 999L) / 1000L;
        return Math.max(nowCeilingSeconds, resetCeilingSeconds);
    }

    private static long toLong(Object value, long fallback) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    @SuppressWarnings("rawtypes")
    private static DefaultRedisScript<List> createScript() {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setResultType(List.class);
        script.setScriptText("""
                local key = KEYS[1]
                local now = tonumber(ARGV[1])
                local window_ms = tonumber(ARGV[2])
                local limit = tonumber(ARGV[3])
                local member = ARGV[4]
                local cutoff = now - window_ms
                redis.call('ZREMRANGEBYSCORE', key, '-inf', cutoff)
                local count = redis.call('ZCARD', key)
                if count >= limit then
                  local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
                  local oldest_ms = now
                  if oldest and #oldest >= 2 then
                    oldest_ms = tonumber(oldest[2])
                  end
                  return {0, count, oldest_ms}
                end
                redis.call('ZADD', key, now, member)
                redis.call('PEXPIRE', key, window_ms)
                local new_count = count + 1
                local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
                local oldest_ms = now
                if oldest and #oldest >= 2 then
                  oldest_ms = tonumber(oldest[2])
                end
                return {1, new_count, oldest_ms}
                """);
        return script;
    }
}
