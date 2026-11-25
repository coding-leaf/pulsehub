package com.pulsehub.api.messaging;

import com.pulsehub.api.notification.RadarMatchDeliveryService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Config-guarded Redis Stream consumer poller for {@code pulse:radar_matches}
 * ({@code cg-api-notifications}). Reclaims idle pending messages and routes
 * poison-pill entries to {@code pulse:dlq} after 3 failed attempts.
 */
@Component
@ConditionalOnProperty(prefix = "pulsehub.streams", name = "enabled", havingValue = "true")
public class RadarMatchesStreamPoller {

    private static final Logger log = LoggerFactory.getLogger(RadarMatchesStreamPoller.class);
    private static final int BATCH_SIZE = 20;
    private static final int MAX_ATTEMPTS = 3;
    private static final Duration MIN_CLAIM_IDLE = Duration.ofSeconds(30);

    private final StringRedisTemplate redisTemplate;
    private final RadarMatchDeliveryService deliveryService;
    private final DlqPublisher dlqPublisher;
    private final String consumerName = "api-java-notify-" + UUID.randomUUID().toString().substring(0, 8);
    private final ConcurrentHashMap<String, Integer> localAttempts = new ConcurrentHashMap<>();
    private volatile boolean groupInitialized = false;

    public RadarMatchesStreamPoller(
            StringRedisTemplate redisTemplate,
            RadarMatchDeliveryService deliveryService,
            DlqPublisher dlqPublisher
    ) {
        this.redisTemplate = redisTemplate;
        this.deliveryService = deliveryService;
        this.dlqPublisher = dlqPublisher;
    }

    @Scheduled(fixedDelayString = "${pulsehub.streams.poll-delay-ms:2000}")
    public void pollRadarMatches() {
        try {
            ensureConsumerGroup();
            reclaimPendingMessages();

            List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                    Consumer.from(StreamTopics.CG_API_NOTIFICATIONS, consumerName),
                    StreamReadOptions.empty().count(BATCH_SIZE),
                    StreamOffset.create(StreamTopics.RADAR_MATCHES, ReadOffset.lastConsumed())
            );
            if (records == null || records.isEmpty()) {
                return;
            }
            for (MapRecord<String, Object, Object> record : records) {
                processRecordWithDlq(record, 1);
            }
        } catch (Exception ex) {
            if (hasCauseMessageContaining(ex, "NOGROUP")) {
                groupInitialized = false;
            }
            log.debug("Redis radar_matches poll skipped or failed: {}", ex.getMessage());
        }
    }

    private void reclaimPendingMessages() {
        StreamOperations<String, Object, Object> streamOps = redisTemplate.opsForStream();
        PendingMessages pending = streamOps.pending(
                StreamTopics.RADAR_MATCHES,
                StreamTopics.CG_API_NOTIFICATIONS,
                Range.unbounded(),
                BATCH_SIZE
        );
        if (pending == null || pending.isEmpty()) {
            return;
        }

        List<RecordId> idsToClaim = new ArrayList<>();
        Map<String, Integer> deliveryCounts = new ConcurrentHashMap<>();
        for (PendingMessage message : pending) {
            if (message.getElapsedTimeSinceLastDelivery().compareTo(MIN_CLAIM_IDLE) >= 0) {
                idsToClaim.add(message.getId());
                deliveryCounts.put(message.getIdAsString(), (int) message.getTotalDeliveryCount());
            }
        }
        if (idsToClaim.isEmpty()) {
            return;
        }

        List<MapRecord<String, Object, Object>> claimed = streamOps.claim(
                StreamTopics.RADAR_MATCHES,
                StreamTopics.CG_API_NOTIFICATIONS,
                consumerName,
                MIN_CLAIM_IDLE,
                idsToClaim.toArray(RecordId[]::new)
        );
        if (claimed == null || claimed.isEmpty()) {
            return;
        }
        for (MapRecord<String, Object, Object> record : claimed) {
            int priorAttempts = deliveryCounts.getOrDefault(record.getId().getValue(), 1);
            processRecordWithDlq(record, Math.max(1, priorAttempts));
        }
    }

    private void processRecordWithDlq(MapRecord<String, Object, Object> record, int redisDeliveryCount) {
        String entryId = record.getId().getValue();
        int attempt = Math.max(redisDeliveryCount, localAttempts.merge(entryId, 1, Integer::sum));
        try {
            StreamEnvelope envelope = toEnvelope(record.getValue());
            deliveryService.processMatchEnvelope(envelope);
            redisTemplate.opsForStream().acknowledge(
                    StreamTopics.RADAR_MATCHES,
                    StreamTopics.CG_API_NOTIFICATIONS,
                    record.getId()
            );
            localAttempts.remove(entryId);
        } catch (Exception ex) {
            log.warn("Failed to process radar_match entry={} attempt={}: {}", entryId, attempt, ex.getMessage());
            if (attempt >= MAX_ATTEMPTS) {
                dlqPublisher.publishDeadLetter(
                        StreamTopics.RADAR_MATCHES,
                        entryId,
                        ex.getMessage(),
                        attempt,
                        record.getValue()
                );
                redisTemplate.opsForStream().acknowledge(
                        StreamTopics.RADAR_MATCHES,
                        StreamTopics.CG_API_NOTIFICATIONS,
                        record.getId()
                );
                localAttempts.remove(entryId);
            }
        }
    }

    private void ensureConsumerGroup() {
        if (groupInitialized) {
            return;
        }
        try {
            redisTemplate.opsForStream().createGroup(
                    StreamTopics.RADAR_MATCHES,
                    ReadOffset.from("0-0"),
                    StreamTopics.CG_API_NOTIFICATIONS
            );
            groupInitialized = true;
        } catch (Exception ex) {
            if (hasCauseMessageContaining(ex, "BUSYGROUP")) {
                groupInitialized = true;
                log.debug("Consumer group {} already exists", StreamTopics.CG_API_NOTIFICATIONS);
            } else {
                log.debug("Deferred consumer group creation for {}: {}",
                        StreamTopics.CG_API_NOTIFICATIONS, ex.getMessage());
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
