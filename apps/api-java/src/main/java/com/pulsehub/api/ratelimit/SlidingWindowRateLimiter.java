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

    private static final DefaultRedisScript<Long> SLIDING_WINDOW_SCRIPT = createScript();

    private final StringRedisTemplate redisTemplate;
    private final ConcurrentHashMap<String, Deque<Long>> localFallbackBuckets = new ConcurrentHashMap<>();

    public SlidingWindowRateLimiter(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public void checkAllowed(RateLimitPolicy policy, String subject) {
        String normalizedSubject = (subject == null || subject.isBlank()) ? "unknown" : subject.trim();
        String key = KEY_PREFIX + policy.scope() + ":" + normalizedSubject;
        long nowMs = System.currentTimeMillis();
        long windowMs = policy.window().toMillis();

        boolean allowed;
        try {
            String member = nowMs + ":" + UUID.randomUUID().toString().substring(0, 8);
            Long result = redisTemplate.execute(
                    SLIDING_WINDOW_SCRIPT,
                    List.of(key),
                    String.valueOf(nowMs),
                    String.valueOf(windowMs),
                    String.valueOf(policy.limit()),
                    member
            );
            allowed = result == null || result == 1L;
        } catch (Exception ex) {
            log.warn("Redis rate limiter unavailable for key={}; applying local fallback window: {}",
                    key, ex.getMessage());
            allowed = allowLocally(key, nowMs, windowMs, policy.limit());
        }

        if (!allowed) {
            throw new PulseHubException(
                    ErrorCode.RATE_LIMITED,
                    "rate limit exceeded for " + policy.scope()
            );
        }
    }

    private boolean allowLocally(String key, long nowMs, long windowMs, int limit) {
        long cutoff = nowMs - windowMs;
        Deque<Long> timestamps = localFallbackBuckets.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= limit) {
                return false;
            }
            timestamps.addLast(nowMs);
            return true;
        }
    }

    private static DefaultRedisScript<Long> createScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setResultType(Long.class);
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
                  return 0
                end
                redis.call('ZADD', key, now, member)
                redis.call('PEXPIRE', key, window_ms)
                return 1
                """);
        return script;
    }
}
