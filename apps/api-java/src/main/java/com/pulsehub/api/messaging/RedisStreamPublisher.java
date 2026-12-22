package com.pulsehub.api.messaging;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Shared Redis Streams publisher enforcing {@link StreamTopics#MAX_STREAM_LEN}
 * approximate trimming and consistent {@link PulseHubException} translation.
 */
@Component
public class RedisStreamPublisher {

    private final StringRedisTemplate redisTemplate;

    public RedisStreamPublisher(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public RecordId publish(String streamKey, StreamEnvelope envelope) {
        MapRecord<String, String, String> record = StreamRecords
                .newRecord()
                .in(streamKey)
                .ofMap(envelope.toFieldMap());
        try {
            return redisTemplate.opsForStream().add(
                    record,
                    RedisStreamCommands.XAddOptions.maxlen(StreamTopics.MAX_STREAM_LEN).approximateTrimming(true)
            );
        } catch (DataAccessException ex) {
            throw new PulseHubException(
                    ErrorCode.DEPENDENCY_UNAVAILABLE,
                    "Redis 消息总线暂时不可用，请稍后重试",
                    ex
            );
        }
    }
}
