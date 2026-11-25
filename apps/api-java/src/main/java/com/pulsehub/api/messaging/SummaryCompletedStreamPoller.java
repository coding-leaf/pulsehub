package com.pulsehub.api.messaging;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Config-guarded Redis Stream consumer poller for {@code pulse:summary_completed}.
 * Disabled in offline tests and only active when {@code pulsehub.streams.enabled=true}
 * and a {@link RedisConnectionFactory} bean exists.
 */
@Configuration
@EnableScheduling
@ConditionalOnBean(RedisConnectionFactory.class)
@ConditionalOnProperty(prefix = "pulsehub.streams", name = "enabled", havingValue = "true")
public class SummaryCompletedStreamPoller {

    private static final Logger log = LoggerFactory.getLogger(SummaryCompletedStreamPoller.class);

    private final StringRedisTemplate redisTemplate;
    private final SummaryCompletedHandler handler;
    private final String consumerName = "api-java-" + UUID.randomUUID().toString().substring(0, 8);
    private volatile boolean groupInitialized = false;

    public SummaryCompletedStreamPoller(StringRedisTemplate redisTemplate, SummaryCompletedHandler handler) {
        this.redisTemplate = redisTemplate;
        this.handler = handler;
    }

    @Scheduled(fixedDelayString = "${pulsehub.streams.poll-delay-ms:2000}")
    public void pollSummaryCompleted() {
        try {
            ensureConsumerGroup();
            List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                    Consumer.from(StreamTopics.CG_API_EVENTS, consumerName),
                    StreamReadOptions.empty().count(20),
                    StreamOffset.create(StreamTopics.SUMMARY_COMPLETED, ReadOffset.lastConsumed())
            );
            if (records == null || records.isEmpty()) {
                return;
            }
            for (MapRecord<String, Object, Object> record : records) {
                StreamEnvelope envelope = toEnvelope(record.getValue());
                handler.handleEnvelope(envelope);
                redisTemplate.opsForStream().acknowledge(
                        StreamTopics.SUMMARY_COMPLETED,
                        StreamTopics.CG_API_EVENTS,
                        record.getId()
                );
            }
        } catch (Exception ex) {
            if (hasCauseMessageContaining(ex, "NOGROUP")) {
                groupInitialized = false;
            }
            log.debug("Redis Stream poll skipped or failed: {}", ex.getMessage());
        }
    }

    private void ensureConsumerGroup() {
        if (groupInitialized) {
            return;
        }
        try {
            redisTemplate.opsForStream().createGroup(
                    StreamTopics.SUMMARY_COMPLETED,
                    ReadOffset.from("0-0"),
                    StreamTopics.CG_API_EVENTS
            );
            groupInitialized = true;
        } catch (Exception ex) {
            if (hasCauseMessageContaining(ex, "BUSYGROUP")) {
                groupInitialized = true;
                log.debug("Consumer group {} already exists", StreamTopics.CG_API_EVENTS);
            } else {
                log.debug("Deferred consumer group creation for {}: {}", StreamTopics.CG_API_EVENTS, ex.getMessage());
                throw ex;
            }
        }
    }

    private static boolean hasCauseMessageContaining(Throwable error, String token) {
        Throwable cursor = error;
        while (cursor != null) {
            String message = cursor.getMessage();
            if (message != null && message.contains(token)) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static StreamEnvelope toEnvelope(Map<Object, Object> values) {
        String occurredAtRaw = stringVal(values.get("occurred_at"));
        Instant occurredAt = occurredAtRaw.isBlank() ? Instant.now() : Instant.parse(occurredAtRaw);
        return new StreamEnvelope(
                stringVal(values.get("event_id")),
                stringVal(values.get("event_type")),
                stringVal(values.get("schema_version")),
                occurredAt,
                stringVal(values.get("trace_id")),
                stringVal(values.get("producer")),
                stringVal(values.get("payload"))
        );
    }

    private static String stringVal(Object value) {
        return value == null ? "" : value.toString();
    }
}
