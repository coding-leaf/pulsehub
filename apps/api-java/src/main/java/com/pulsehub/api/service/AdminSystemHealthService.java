package com.pulsehub.api.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload.AlertStatus;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload.DependencyStatus;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload.StreamBacklogStatus;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload.WorkerHeartbeatStatus;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.messaging.StreamTopics;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Aggregates live dependency probes, worker heartbeat telemetry, Redis Streams backlog/pending counts,
 * and active operational warnings for {@code GET /api/v1/admin/system-health}.
 */
@Service
public class AdminSystemHealthService {

    private static final Logger log = LoggerFactory.getLogger(AdminSystemHealthService.class);
    private static final List<String> WORKER_ROLES = List.of("consumer", "scheduler");
    private static final List<StreamSpec> MONITORED_STREAMS = List.of(
            new StreamSpec(StreamTopics.SUMMARY_REQUESTS, StreamTopics.CG_WORKER_SYNTHESIS),
            new StreamSpec(StreamTopics.SUMMARY_COMPLETED, StreamTopics.CG_API_EVENTS),
            new StreamSpec(StreamTopics.RADAR_SYNC, StreamTopics.CG_WORKER_RADARS),
            new StreamSpec(StreamTopics.OPS_COMMANDS, StreamTopics.CG_WORKER_OPS),
            new StreamSpec(StreamTopics.AI_REQUESTS, StreamTopics.CG_WORKER_AI),
            new StreamSpec(StreamTopics.RADAR_MATCHES, StreamTopics.CG_API_NOTIFICATIONS),
            new StreamSpec(StreamTopics.DLQ, StreamTopics.CG_ADMIN_OPS)
    );

    private final PulseHubProperties properties;
    private final MongoTemplate mongoTemplate;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    @Autowired
    public AdminSystemHealthService(
            PulseHubProperties properties,
            ObjectProvider<MongoTemplate> mongoTemplateProvider,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectMapper objectMapper
    ) {
        this(
                properties,
                mongoTemplateProvider != null ? mongoTemplateProvider.getIfAvailable() : null,
                redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null,
                objectMapper
        );
    }

    public AdminSystemHealthService(
            PulseHubProperties properties,
            MongoTemplate mongoTemplate,
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper
    ) {
        this.properties = properties;
        this.mongoTemplate = mongoTemplate;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public AdminSystemHealthPayload getSystemHealth() {
        Instant now = Instant.now();
        PulseHubProperties.OpsAlertProperties alertProps = properties.opsAlert();
        AdminOpsAlertService.EffectiveHealthAlertSettings effectiveAlerts =
                AdminOpsAlertService.resolveHealthAlertSettings(mongoTemplate, alertProps);

        DependencyStatus mongoStatus = OpsSignalEvaluator.probeMongo(mongoTemplate);
        DependencyStatus redisStatus = OpsSignalEvaluator.probeRedis(redisTemplate);
        Map<String, DependencyStatus> dependencies = new LinkedHashMap<>();
        dependencies.put("mongo", mongoStatus);
        dependencies.put("redis", redisStatus);

        List<WorkerHeartbeatStatus> workers = new ArrayList<>(WORKER_ROLES.size());
        for (String role : WORKER_ROLES) {
            workers.add(readWorkerHeartbeat(role, now, alertProps.workerHeartbeatMaxAgeSeconds()));
        }

        List<StreamBacklogStatus> streams = new ArrayList<>(MONITORED_STREAMS.size());
        long dlqLength = 0L;
        for (StreamSpec spec : MONITORED_STREAMS) {
            StreamBacklogStatus status = inspectStream(spec);
            streams.add(status);
            if (StreamTopics.DLQ.equals(spec.stream())) {
                dlqLength = status.length();
            }
        }

        List<String> activeWarnings = collectActiveWarnings(
                now,
                mongoStatus,
                redisStatus,
                workers,
                dlqLength,
                effectiveAlerts.dlqThreshold()
        );

        AlertStatus alertStatus = new AlertStatus(
                effectiveAlerts.webhookConfigured(),
                effectiveAlerts.emailConfigured(),
                effectiveAlerts.cooldownSeconds(),
                activeWarnings
        );

        String overallStatus = (HealthService.STATUS_DOWN.equals(mongoStatus.status())
                || HealthService.STATUS_DOWN.equals(redisStatus.status())
                || !activeWarnings.isEmpty())
                ? HealthService.STATUS_DEGRADED
                : HealthService.STATUS_UP;

        return new AdminSystemHealthPayload(
                overallStatus,
                now,
                dependencies,
                workers,
                streams,
                alertStatus
        );
    }

    public WorkerHeartbeatStatus readWorkerHeartbeat(String role, Instant now, int maxAgeSeconds) {
        return OpsSignalEvaluator.readWorkerHeartbeat(redisTemplate, objectMapper, role, now, maxAgeSeconds);
    }

    private StreamBacklogStatus inspectStream(StreamSpec spec) {
        if (redisTemplate == null) {
            return new StreamBacklogStatus(spec.stream(), 0L, 0L);
        }
        long length = 0L;
        long pending = 0L;
        try {
            Long size = redisTemplate.opsForStream().size(spec.stream());
            length = size != null ? Math.max(0L, size) : 0L;
        } catch (Exception ex) {
            log.debug("Failed to read XLEN for {}: {}", spec.stream(), ex.getMessage());
        }
        try {
            PendingMessagesSummary summary = redisTemplate.opsForStream().pending(spec.stream(), spec.group());
            if (summary != null) {
                pending = Math.max(0L, summary.getTotalPendingMessages());
            }
        } catch (Exception ex) {
            log.debug("Pending summary unavailable for stream={} group={}: {}",
                    spec.stream(), spec.group(), ex.getMessage());
        }
        return new StreamBacklogStatus(spec.stream(), length, pending);
    }

    private List<String> collectActiveWarnings(
            Instant now,
            DependencyStatus mongoStatus,
            DependencyStatus redisStatus,
            List<WorkerHeartbeatStatus> workers,
            long dlqLength,
            int dlqThreshold
    ) {
        List<String> warnings = new ArrayList<>();
        if (HealthService.STATUS_DOWN.equals(mongoStatus.status())) {
            warnings.add("MongoDB 连通性异常");
        }
        if (HealthService.STATUS_DOWN.equals(redisStatus.status())) {
            warnings.add("Redis 连通性异常");
        }
        if (HealthService.STATUS_UP.equals(redisStatus.status())) {
            boolean consumerOnline = workers.stream()
                    .filter(w -> "consumer".equals(w.role()))
                    .map(WorkerHeartbeatStatus::online)
                    .findFirst()
                    .orElse(false);
            if (!consumerOnline) {
                warnings.add("Worker consumer 心跳离线或超时");
            }
            if (dlqLength >= dlqThreshold) {
                warnings.add("DLQ 死信队列积压达到阈值 (" + dlqLength + " >= " + dlqThreshold + ")");
            }
        }
        if (mongoTemplate != null && HealthService.STATUS_UP.equals(mongoStatus.status())) {
            OpsSignalEvaluator.MongoSignals signals = OpsSignalEvaluator.evaluateMongoSignals(mongoTemplate, now);
            if (signals.aiCircuitOpen()) {
                warnings.add("今日 AI 日预算已触发自动熔断");
            }
            if (signals.aiEmergencyStop()) {
                warnings.add("AI 一键急停开关当前处于开启状态");
            }
            if (signals.failedPipelineRuns24h() > 0L) {
                warnings.add("近 24 小时存在 " + signals.failedPipelineRuns24h() + " 次失败的采集流水线任务");
            }
        }
        return warnings;
    }

    private record StreamSpec(String stream, String group) {
    }
}
