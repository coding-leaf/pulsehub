package com.pulsehub.api.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload.DependencyStatus;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload.WorkerHeartbeatStatus;
import com.pulsehub.api.common.BsonDocumentUtils;
import com.pulsehub.api.messaging.StreamTopics;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Shared MongoDB/Redis probe and operational signal evaluator used across
 * {@link HealthService}, {@link AdminSystemHealthService}, and {@link AdminOpsAlertService}.
 */
public final class OpsSignalEvaluator {

    private static final Logger log = LoggerFactory.getLogger(OpsSignalEvaluator.class);

    private OpsSignalEvaluator() {
    }

    public static DependencyStatus probeMongo(MongoTemplate mongoTemplate) {
        if (mongoTemplate == null) {
            return new DependencyStatus(HealthService.STATUS_UNKNOWN, null, "MongoTemplate unavailable");
        }
        long startNs = System.nanoTime();
        try {
            mongoTemplate.getDb().runCommand(new Document("ping", 1));
            long latencyMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            return new DependencyStatus(HealthService.STATUS_UP, latencyMs, null);
        } catch (Exception ex) {
            long latencyMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            return new DependencyStatus(HealthService.STATUS_DOWN, latencyMs, ex.getMessage());
        }
    }

    public static DependencyStatus probeRedis(StringRedisTemplate redisTemplate) {
        if (redisTemplate == null) {
            return new DependencyStatus(HealthService.STATUS_UNKNOWN, null, "StringRedisTemplate unavailable");
        }
        long startNs = System.nanoTime();
        try {
            String pong = redisTemplate.execute((RedisCallback<String>) connection -> connection.ping());
            long latencyMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            if (pong != null && !pong.isBlank()) {
                return new DependencyStatus(HealthService.STATUS_UP, latencyMs, null);
            }
            return new DependencyStatus(HealthService.STATUS_DOWN, latencyMs, "empty ping response");
        } catch (Exception ex) {
            long latencyMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            return new DependencyStatus(HealthService.STATUS_DOWN, latencyMs, ex.getMessage());
        }
    }

    public static WorkerHeartbeatStatus readWorkerHeartbeat(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            String role,
            Instant now,
            int maxAgeSeconds
    ) {
        if (redisTemplate == null) {
            return new WorkerHeartbeatStatus(role, false, null, null, null);
        }
        String key = StreamTopics.WORKER_HEARTBEAT_PREFIX + role;
        try {
            String raw = redisTemplate.opsForValue().get(key);
            if (raw == null || raw.isBlank()) {
                return new WorkerHeartbeatStatus(role, false, null, null, null);
            }
            JsonNode node = objectMapper.readTree(raw);
            String consumer = node.hasNonNull("consumer") ? node.get("consumer").asText() : null;
            Instant updatedAt = BsonDocumentUtils.toInstant(
                    node.hasNonNull("updated_at") ? node.get("updated_at").asText() : null
            );
            Long ageSeconds = updatedAt != null
                    ? Math.max(0L, Duration.between(updatedAt, now).getSeconds())
                    : null;
            boolean online = ageSeconds != null && ageSeconds <= maxAgeSeconds;
            return new WorkerHeartbeatStatus(role, online, consumer, updatedAt, ageSeconds);
        } catch (Exception ex) {
            log.debug("Failed to read worker heartbeat key={}: {}", key, ex.getMessage());
            return new WorkerHeartbeatStatus(role, false, null, null, null);
        }
    }

    public static MongoSignals evaluateMongoSignals(MongoTemplate mongoTemplate, Instant now) {
        if (mongoTemplate == null) {
            return new MongoSignals(false, false, 0L);
        }
        try {
            String todayUtc = LocalDate.ofInstant(now, ZoneOffset.UTC).toString();
            Document budgetDoc = mongoTemplate.findOne(
                    Query.query(Criteria.where("day").is(todayUtc)),
                    Document.class,
                    AdminAiBillingService.COLLECTION_DAILY
            );
            Document configDoc = mongoTemplate.findOne(
                    Query.query(Criteria.where("_id").is(AdminAiBillingService.GLOBAL_CONFIG_ID)),
                    Document.class,
                    AdminAiBillingService.COLLECTION_CONFIG
            );
            boolean circuitOpen = budgetDoc != null && Boolean.TRUE.equals(budgetDoc.get("circuit_open"));
            boolean emergencyStop = configDoc != null && Boolean.TRUE.equals(configDoc.get("emergency_stop"));
            Instant since24h = now.minus(Duration.ofHours(24));
            long failedRuns = mongoTemplate.count(
                    Query.query(Criteria.where("status").is("failed").and("started_at").gte(since24h)),
                    "pipeline_runs"
            );
            return new MongoSignals(circuitOpen, emergencyStop, failedRuns);
        } catch (Exception ex) {
            log.debug("Failed to inspect Mongo operational warning signals: {}", ex.getMessage());
            return new MongoSignals(false, false, 0L);
        }
    }

    public static long readDlqLength(StringRedisTemplate redisTemplate) {
        if (redisTemplate == null) {
            return 0L;
        }
        try {
            Long size = redisTemplate.opsForStream().size(StreamTopics.DLQ);
            return size != null ? Math.max(0L, size) : 0L;
        } catch (Exception ex) {
            log.debug("Failed to read DLQ length: {}", ex.getMessage());
            return 0L;
        }
    }

    public record MongoSignals(
            boolean aiCircuitOpen,
            boolean aiEmergencyStop,
            long failedPipelineRuns24h
    ) {
    }
}
