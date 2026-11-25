package com.pulsehub.api.messaging;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Publishes {@link StreamEnvelope} messages to {@code pulse:radar_sync}
 * with approximate {@code MAXLEN ~ 10000} trimming.
 */
@Service
public class RadarSyncPublisher {

    private final StringRedisTemplate redisTemplate;

    public RadarSyncPublisher(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public RecordId publishRadarSync(StreamEnvelope envelope) {
        return publish(StreamTopics.RADAR_SYNC, envelope);
    }

    RecordId publish(String streamKey, StreamEnvelope envelope) {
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
                .in(streamKey)
                .ofMap(fields);

        return redisTemplate.opsForStream().add(
                record,
                RedisStreamCommands.XAddOptions.maxlen(StreamTopics.MAX_STREAM_LEN).approximateTrimming(true)
        );
    }
}
