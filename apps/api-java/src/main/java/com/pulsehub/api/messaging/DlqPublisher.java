package com.pulsehub.api.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Publishes poison-pill messages to {@code pulse:dlq} after exceeding retry attempts.
 */
@Service
public class DlqPublisher {

    private static final Logger log = LoggerFactory.getLogger(DlqPublisher.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public DlqPublisher(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public void publishDeadLetter(String originStream, String entryId, String error, int attempts, Map<Object, Object> rawEnvelope) {
        Map<String, Object> dlqPayload = new LinkedHashMap<>();
        dlqPayload.put("origin_stream", originStream);
        dlqPayload.put("origin_entry_id", entryId);
        dlqPayload.put("error", error != null ? error : "unknown error");
        dlqPayload.put("attempts", attempts);
        dlqPayload.put("raw_envelope", rawEnvelope);

        try {
            String payloadJson = objectMapper.writeValueAsString(dlqPayload);
            String traceId = rawEnvelope != null && rawEnvelope.get("trace_id") != null
                    ? rawEnvelope.get("trace_id").toString()
                    : null;
            StreamEnvelope envelope = StreamEnvelope.dlqEntry(traceId, payloadJson);

            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("event_id", envelope.eventId());
            fields.put("event_type", envelope.eventType());
            fields.put("schema_version", envelope.schemaVersion());
            fields.put("occurred_at", envelope.occurredAt().toString());
            fields.put("trace_id", envelope.traceId());
            fields.put("producer", envelope.producer());
            fields.put("payload", envelope.payload());

            MapRecord<String, String, String> record = StreamRecords
                    .newRecord()
                    .in(StreamTopics.DLQ)
                    .ofMap(fields);

            redisTemplate.opsForStream().add(
                    record,
                    RedisStreamCommands.XAddOptions.maxlen(StreamTopics.MAX_STREAM_LEN).approximateTrimming(true)
            );
        } catch (JsonProcessingException ex) {
            log.error("Failed to serialize DLQ payload for stream={} entry={}: {}", originStream, entryId, ex.getMessage());
        }
    }
}
