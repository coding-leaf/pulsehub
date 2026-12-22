package com.pulsehub.api.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.service.EventCacheVersionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Processes {@code pulse:summary_completed} envelopes for {@code cg-api-events}
 * by bumping {@code pulse:cache:events:ver:{channel_key}} without ever calling {@code KEYS *}.
 * Redis cache-invalidation failures propagate so pollers retry instead of prematurely ACKing.
 */
@Service
public class SummaryCompletedHandler {

    private static final Logger log = LoggerFactory.getLogger(SummaryCompletedHandler.class);

    private final EventCacheVersionService cacheVersionService;
    private final ObjectMapper objectMapper;

    @Autowired
    public SummaryCompletedHandler(EventCacheVersionService cacheVersionService, ObjectMapper objectMapper) {
        this.cacheVersionService = cacheVersionService;
        this.objectMapper = objectMapper;
    }

    public SummaryCompletedHandler(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this(new EventCacheVersionService(redisTemplate), objectMapper);
    }

    public void handleEnvelope(StreamEnvelope envelope) {
        if (envelope == null || envelope.payload() == null || envelope.payload().isBlank()) {
            return;
        }
        JsonNode payloadNode;
        try {
            payloadNode = objectMapper.readTree(envelope.payload());
        } catch (JsonProcessingException ex) {
            log.warn("Failed to parse summary_completed payload for event_id={}: {}",
                    envelope.eventId(), ex.getMessage());
            return;
        }
        String channelKey = payloadNode.path("channel_key").asText("");
        if (channelKey.isBlank()) {
            return;
        }
        bumpChannelCacheVersion(channelKey);
    }

    public void bumpChannelCacheVersion(String channelKey) {
        cacheVersionService.bump(channelKey);
    }
}
