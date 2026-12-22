package com.pulsehub.api.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Publishes poison-pill messages to {@code pulse:dlq} after exceeding retry attempts.
 * Serialization and Redis failures propagate so pollers never ACK/drop poison-pill messages.
 */
@Service
public class DlqPublisher {

    private static final Logger log = LoggerFactory.getLogger(DlqPublisher.class);

    private final RedisStreamPublisher streamPublisher;
    private final ObjectMapper objectMapper;

    @Autowired
    public DlqPublisher(RedisStreamPublisher streamPublisher, ObjectMapper objectMapper) {
        this.streamPublisher = streamPublisher;
        this.objectMapper = objectMapper;
    }

    public DlqPublisher(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this(new RedisStreamPublisher(redisTemplate), objectMapper);
    }

    public void publishDeadLetter(String originStream, String entryId, String error, int attempts, Map<Object, Object> rawEnvelope) {
        Map<String, Object> dlqPayload = new LinkedHashMap<>();
        dlqPayload.put("origin_stream", originStream);
        dlqPayload.put("origin_entry_id", entryId);
        dlqPayload.put("error", error != null ? error : "unknown error");
        dlqPayload.put("attempts", attempts);
        dlqPayload.put("raw_envelope", rawEnvelope);

        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(dlqPayload);
        } catch (JsonProcessingException ex) {
            log.error("Failed to serialize DLQ payload for stream={} entry={}: {}", originStream, entryId, ex.getMessage());
            throw new IllegalStateException("Failed to serialize DLQ payload for stream=" + originStream + " entry=" + entryId, ex);
        }

        String traceId = rawEnvelope != null && rawEnvelope.get("trace_id") != null
                ? rawEnvelope.get("trace_id").toString()
                : null;
        StreamEnvelope envelope = StreamEnvelope.dlqEntry(traceId, payloadJson);
        streamPublisher.publish(StreamTopics.DLQ, envelope);
    }
}
