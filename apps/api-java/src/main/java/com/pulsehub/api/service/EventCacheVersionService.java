package com.pulsehub.api.service;

import com.pulsehub.api.messaging.StreamTopics;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Centralized versioned cache-key invalidation for {@code pulse:cache:events:ver:*}.
 * Never calls blocking {@code KEYS *}.
 */
@Service
public class EventCacheVersionService {

    private static final Logger log = LoggerFactory.getLogger(EventCacheVersionService.class);
    public static final Duration CACHE_VERSION_TTL = Duration.ofHours(24);

    private final StringRedisTemplate redisTemplate;

    public EventCacheVersionService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * Strict bump that propagates Redis failures (used by stream consumers before XACK).
     */
    public void bump(String suffix) {
        String key = StreamTopics.CACHE_EVENTS_VER_PREFIX + suffix;
        redisTemplate.opsForValue().increment(key);
        redisTemplate.expire(key, CACHE_VERSION_TTL);
    }

    /**
     * Best-effort bump for admin mutations where Redis unavailability must not abort DB state updates.
     */
    public void bumpPlazaSafe(String channelKey) {
        if (redisTemplate == null) {
            return;
        }
        bumpSingleSafe("all");
        if (channelKey != null && !channelKey.isBlank() && !"all".equals(channelKey.trim())) {
            bumpSingleSafe(channelKey.trim());
        }
    }

    public static void bumpPlazaSafe(StringRedisTemplate redisTemplate, String channelKey) {
        if (redisTemplate == null) {
            return;
        }
        new EventCacheVersionService(redisTemplate).bumpPlazaSafe(channelKey);
    }

    private void bumpSingleSafe(String suffix) {
        String key = StreamTopics.CACHE_EVENTS_VER_PREFIX + suffix;
        try {
            redisTemplate.opsForValue().increment(key);
            redisTemplate.expire(key, CACHE_VERSION_TTL);
        } catch (Exception ex) {
            log.warn("Redis unavailable while bumping event cache version key={}: {}", key, ex.getMessage());
        }
    }
}
