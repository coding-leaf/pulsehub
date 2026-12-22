package com.pulsehub.api.messaging;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Publishes {@link StreamEnvelope} messages to {@code pulse:summary_requests}
 * with approximate {@code MAXLEN ~ 10000} trimming.
 */
@Service
public class SummaryStreamPublisher {

    private final RedisStreamPublisher streamPublisher;

    @Autowired
    public SummaryStreamPublisher(RedisStreamPublisher streamPublisher) {
        this.streamPublisher = streamPublisher;
    }

    public SummaryStreamPublisher(StringRedisTemplate redisTemplate) {
        this(new RedisStreamPublisher(redisTemplate));
    }

    public RecordId publishSummaryRequest(StreamEnvelope envelope) {
        return streamPublisher.publish(StreamTopics.SUMMARY_REQUESTS, envelope);
    }
}
