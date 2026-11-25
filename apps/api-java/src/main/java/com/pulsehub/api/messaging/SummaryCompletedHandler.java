package com.pulsehub.api.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Processes {@code pulse:summary_completed} envelopes for {@code cg-api-events}
 * by bumping {@code pulse:cache:events:ver:{channel_key}} without ever calling {@code KEYS *}.
 */
@Service
public class SummaryCompletedHandler {

    private static final Logger log = LoggerFactory.getLogger(SummaryCompletedHandler.class);
    private static final Duration CACHE_VERSION_TTL = Duration.ofHours(24);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public SummaryCompletedHandler(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public void handleEnvelope(StreamEnvelope envelope) {
        if (envelope == null || envelope.payload() == null || envelope.payload().isBlank()) {
            return;
        }
        try {
            JsonNode payloadNode = objectMapper.readTree(envelope.payload());
            String channelKey = payloadNode.path("channel_key").asText("");
            if (channelKey.isBlank()) {
                return;
            }
            bumpChannelCacheVersion(channelKey);
        } catch (Exception ex) {
            log.warn("Failed to parse summary_completed payload for event_id={}: {}",
                    envelope.eventId(), ex.getMessage());
        }
    }

    public void bumpChannelCacheVersion(String channelKey) {
        String key = StreamTopics.CACHE_EVENTS_VER_PREFIX + channelKey;
        redisTemplate.opsForValue().increment(key);
        redisTemplate.expire(key, CACHE_VERSION_TTL);
    }
}
