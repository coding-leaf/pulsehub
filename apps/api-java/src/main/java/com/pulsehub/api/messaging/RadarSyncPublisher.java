package com.pulsehub.api.messaging;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Publishes {@link StreamEnvelope} messages to {@code pulse:radar_sync}
 * with approximate {@code MAXLEN ~ 10000} trimming.
 */
@Service
public class RadarSyncPublisher {

    private final RedisStreamPublisher streamPublisher;

    @Autowired
    public RadarSyncPublisher(RedisStreamPublisher streamPublisher) {
        this.streamPublisher = streamPublisher;
    }

    public RadarSyncPublisher(StringRedisTemplate redisTemplate) {
        this(new RedisStreamPublisher(redisTemplate));
    }

    public RecordId publishRadarSync(StreamEnvelope envelope) {
        return publish(StreamTopics.RADAR_SYNC, envelope);
    }

    RecordId publish(String streamKey, StreamEnvelope envelope) {
        return streamPublisher.publish(streamKey, envelope);
    }
}
