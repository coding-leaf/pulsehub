package com.pulsehub.api.messaging;

import com.pulsehub.api.common.TraceContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

/**
 * Shared Redis Streams consumer poller handling consumer group initialization,
 * {@code NOGROUP} recovery, idle PEL reclaim, retry counting, and DLQ routing.
 */
public abstract class AbstractRedisStreamPoller {

    protected static final int DEFAULT_BATCH_SIZE = 20;
    protected static final int DEFAULT_MAX_ATTEMPTS = 3;
    protected static final Duration DEFAULT_MIN_CLAIM_IDLE = Duration.ofSeconds(30);

    private final Logger log = LoggerFactory.getLogger(getClass());
    private final StringRedisTemplate redisTemplate;
    private final DlqPublisher dlqPublisher;
    private final String streamKey;
    private final String consumerGroup;
    private final String consumerName;
    private final int batchSize;
    private final int maxAttempts;
    private final Duration minClaimIdle;
    private final ConcurrentHashMap<String, Integer> localAttempts = new ConcurrentHashMap<>();
    private volatile boolean groupInitialized = false;

    protected AbstractRedisStreamPoller(
            StringRedisTemplate redisTemplate,
            DlqPublisher dlqPublisher,
            String streamKey,
            String consumerGroup,
            String consumerPrefix
    ) {
        this(
                redisTemplate,
                dlqPublisher,
                streamKey,
                consumerGroup,
                consumerPrefix,
                DEFAULT_BATCH_SIZE,
                DEFAULT_MAX_ATTEMPTS,
                DEFAULT_MIN_CLAIM_IDLE
        );
    }

    protected AbstractRedisStreamPoller(
            StringRedisTemplate redisTemplate,
            DlqPublisher dlqPublisher,
            String streamKey,
            String consumerGroup,
            String consumerPrefix,
            int batchSize,
            int maxAttempts,
            Duration minClaimIdle
    ) {
        this.redisTemplate = redisTemplate;
        this.dlqPublisher = dlqPublisher;
        this.streamKey = streamKey;
        this.consumerGroup = consumerGroup;
        this.consumerName = consumerPrefix + "-" + UUID.randomUUID().toString().substring(0, 8);
        this.batchSize = batchSize;
        this.maxAttempts = maxAttempts;
        this.minClaimIdle = minClaimIdle;
    }

    protected abstract void handleEnvelope(StreamEnvelope envelope);

    protected void poll() {
        try {
            ensureConsumerGroup();
            reclaimPendingMessages();

            List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                    Consumer.from(consumerGroup, consumerName),
                    StreamReadOptions.empty().count(batchSize),
                    StreamOffset.create(streamKey, ReadOffset.lastConsumed())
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
            log.debug("Redis stream poll skipped or failed for stream={}: {}", streamKey, ex.getMessage());
        }
    }

    private void reclaimPendingMessages() {
        StreamOperations<String, Object, Object> streamOps = redisTemplate.opsForStream();
        PendingMessages pending = streamOps.pending(
                streamKey,
                consumerGroup,
                Range.unbounded(),
                batchSize
        );
        if (pending == null || pending.isEmpty()) {
            return;
        }

        List<RecordId> idsToClaim = new ArrayList<>();
        Map<String, Integer> deliveryCounts = new ConcurrentHashMap<>();
        for (PendingMessage message : pending) {
            if (message.getElapsedTimeSinceLastDelivery().compareTo(minClaimIdle) >= 0) {
                idsToClaim.add(message.getId());
                deliveryCounts.put(message.getIdAsString(), (int) message.getTotalDeliveryCount());
            }
        }
        if (idsToClaim.isEmpty()) {
            return;
        }

        List<MapRecord<String, Object, Object>> claimed = streamOps.claim(
                streamKey,
                consumerGroup,
                consumerName,
                minClaimIdle,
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
        String previousTrace = TraceContext.get();
        try {
            StreamEnvelope envelope = StreamEnvelope.fromFieldMap(record.getValue());
            TraceContext.set(TraceContext.resolve(envelope.traceId()));
            handleEnvelope(envelope);
            redisTemplate.opsForStream().acknowledge(streamKey, consumerGroup, record.getId());
            localAttempts.remove(entryId);
        } catch (Exception ex) {
            log.warn("Failed to process stream={} entry={} attempt={}: {}",
                    streamKey, entryId, attempt, ex.getMessage());
            if (attempt >= maxAttempts) {
                dlqPublisher.publishDeadLetter(
                        streamKey,
                        entryId,
                        ex.getMessage(),
                        attempt,
                        record.getValue()
                );
                redisTemplate.opsForStream().acknowledge(streamKey, consumerGroup, record.getId());
                localAttempts.remove(entryId);
            }
        } finally {
            TraceContext.set(previousTrace);
        }
    }

    private void ensureConsumerGroup() {
        if (groupInitialized) {
            return;
        }
        try {
            redisTemplate.opsForStream().createGroup(
                    streamKey,
                    ReadOffset.from("0-0"),
                    consumerGroup
            );
            groupInitialized = true;
        } catch (Exception ex) {
            if (hasCauseMessageContaining(ex, "BUSYGROUP")) {
                groupInitialized = true;
                log.debug("Consumer group {} already exists for stream={}", consumerGroup, streamKey);
            } else {
                log.debug("Deferred consumer group creation for stream={} group={}: {}",
                        streamKey, consumerGroup, ex.getMessage());
                throw ex;
            }
        }
    }

    protected static boolean hasCauseMessageContaining(Throwable error, String token) {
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
}
