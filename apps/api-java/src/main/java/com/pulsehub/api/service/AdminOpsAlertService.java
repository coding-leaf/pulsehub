package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AdminOpsAlertTestPayload;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload.WorkerHeartbeatStatus;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.notification.WebhookClient;
import com.pulsehub.api.security.AuthenticatedUser;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Lightweight scheduled operational alert evaluator & test dispatcher with Redis/local cooldown deduplication.
 * Safe no-op when neither {@code PULSEHUB_OPS_ALERT_WEBHOOK_URL} nor {@code PULSEHUB_OPS_ALERT_EMAIL} is configured.
 */
@Service
public class AdminOpsAlertService {

    private static final Logger log = LoggerFactory.getLogger(AdminOpsAlertService.class);

    private final PulseHubProperties properties;
    private final MongoTemplate mongoTemplate;
    private final StringRedisTemplate redisTemplate;
    private final WebhookClient webhookClient;
    private final MailSender mailSender;
    private final AdminSystemHealthService systemHealthService;
    private final AdminAuditLogService auditLogService;
    private final ConcurrentHashMap<String, Instant> localCooldowns = new ConcurrentHashMap<>();

    @Autowired
    public AdminOpsAlertService(
            PulseHubProperties properties,
            ObjectProvider<MongoTemplate> mongoTemplateProvider,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectProvider<WebhookClient> webhookClientProvider,
            ObjectProvider<MailSender> mailSenderProvider,
            ObjectProvider<AdminSystemHealthService> systemHealthServiceProvider,
            ObjectProvider<AdminAuditLogService> auditLogServiceProvider
    ) {
        this(
                properties,
                mongoTemplateProvider != null ? mongoTemplateProvider.getIfAvailable() : null,
                redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null,
                webhookClientProvider != null ? webhookClientProvider.getIfAvailable() : null,
                mailSenderProvider != null ? mailSenderProvider.getIfAvailable() : null,
                systemHealthServiceProvider != null ? systemHealthServiceProvider.getIfAvailable() : null,
                auditLogServiceProvider != null ? auditLogServiceProvider.getIfAvailable() : null
        );
    }

    public AdminOpsAlertService(
            PulseHubProperties properties,
            MongoTemplate mongoTemplate,
            StringRedisTemplate redisTemplate,
            WebhookClient webhookClient,
            MailSender mailSender,
            AdminSystemHealthService systemHealthService,
            AdminAuditLogService auditLogService
    ) {
        this.properties = properties;
        this.mongoTemplate = mongoTemplate;
        this.redisTemplate = redisTemplate;
        this.webhookClient = webhookClient;
        this.mailSender = mailSender;
        this.systemHealthService = systemHealthService;
        this.auditLogService = auditLogService;
    }

    @Scheduled(fixedDelayString = "${pulsehub.ops-alert.poll-delay-ms:120000}")
    public void pollAndAlert() {
        if (!isAnyChannelConfigured()) {
            return;
        }
        evaluateAndDispatchAlerts();
    }

    public List<String> evaluateAndDispatchAlerts() {
        if (!isAnyChannelConfigured()) {
            return List.of();
        }
        Instant now = Instant.now();
        PulseHubProperties.OpsAlertProperties cfg = properties.opsAlert();
        List<AlertCandidate> candidates = new ArrayList<>();

        if (mongoTemplate != null) {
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
                if (circuitOpen || emergencyStop) {
                    candidates.add(new AlertCandidate(
                            "ai_circuit_or_stop",
                            "【PulseHub 运维告警】AI 熔断或一键急停已触发",
                            "当前状态：circuit_open=" + circuitOpen + "，emergency_stop=" + emergencyStop
                    ));
                }

                Instant since24h = now.minus(Duration.ofHours(24));
                long failedRuns = mongoTemplate.count(
                        Query.query(Criteria.where("status").is("failed").and("started_at").gte(since24h)),
                        "pipeline_runs"
                );
                if (failedRuns > 0L) {
                    candidates.add(new AlertCandidate(
                            "pipeline_failed_24h",
                            "【PulseHub 运维告警】采集流水线出现失败任务",
                            "近 24 小时存在 " + failedRuns + " 次失败的采集/处理流水线运行，请登录管理后台排查。"
                    ));
                }
            } catch (Exception ex) {
                log.warn("Ops alert Mongo check failed: {}", ex.getMessage());
            }
        }

        if (redisTemplate != null) {
            try {
                Long dlqLen = redisTemplate.opsForStream().size(StreamTopics.DLQ);
                long dlqSize = dlqLen != null ? Math.max(0L, dlqLen) : 0L;
                if (dlqSize >= cfg.dlqThreshold()) {
                    candidates.add(new AlertCandidate(
                            "dlq_backlog",
                            "【PulseHub 运维告警】DLQ 死信队列积压超阈值",
                            "当前 pulse:dlq 长度 " + dlqSize + " 已达到阈值 " + cfg.dlqThreshold() + "。"
                    ));
                }
            } catch (Exception ex) {
                log.warn("Ops alert DLQ check failed: {}", ex.getMessage());
            }
        }

        if (systemHealthService != null) {
            WorkerHeartbeatStatus consumer = systemHealthService.readWorkerHeartbeat(
                    "consumer", now, cfg.workerHeartbeatMaxAgeSeconds()
            );
            if (!consumer.online()) {
                candidates.add(new AlertCandidate(
                        "worker_consumer_offline",
                        "【PulseHub 运维告警】Worker consumer 心跳离线",
                        "pulse:heartbeat:worker:consumer 缺失或超过 " + cfg.workerHeartbeatMaxAgeSeconds() + " 秒未更新。"
                ));
            }
        }

        List<String> dispatchedKeys = new ArrayList<>();
        for (AlertCandidate candidate : candidates) {
            if (tryAcquireCooldown(candidate.key(), cfg.cooldownSeconds())) {
                dispatchToChannels(candidate.title(), candidate.body());
                dispatchedKeys.add(candidate.key());
            }
        }
        return dispatchedKeys;
    }

    public AdminOpsAlertTestPayload sendTestAlert(AuthenticatedUser admin, String actorIp) {
        if (!isAnyChannelConfigured()) {
            return new AdminOpsAlertTestPayload(
                    false,
                    0,
                    0,
                    "未配置运维告警渠道，请先设置 PULSEHUB_OPS_ALERT_WEBHOOK_URL 或 PULSEHUB_OPS_ALERT_EMAIL"
            );
        }

        String subject = "【PulseHub 运维告警测试】链路连通性验证";
        String body = "管理员 " + (admin != null ? admin.email() : "admin")
                + " 于 " + Instant.now() + " 触发了 PulseHub 运维告警测试消息。";
        DispatchSummary summary = dispatchToChannels(subject, body);

        if (auditLogService != null && admin != null) {
            auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                    admin,
                    actorIp,
                    "ops.alert_test",
                    "ops",
                    "alerts",
                    null,
                    null,
                    Map.of(
                            "sent", summary.succeeded() > 0,
                            "channels_attempted", summary.attempted(),
                            "channels_succeeded", summary.succeeded()
                    )
            ));
        }

        return new AdminOpsAlertTestPayload(
                summary.succeeded() > 0,
                summary.attempted(),
                summary.succeeded(),
                summary.detail()
        );
    }

    public boolean isAnyChannelConfigured() {
        PulseHubProperties.OpsAlertProperties cfg = properties.opsAlert();
        return !cfg.webhookUrl().isBlank() || !cfg.email().isBlank();
    }

    private boolean tryAcquireCooldown(String alertKey, int cooldownSeconds) {
        Instant now = Instant.now();
        Instant localUntil = localCooldowns.get(alertKey);
        if (localUntil != null) {
            if (localUntil.isAfter(now)) {
                return false;
            }
            localCooldowns.remove(alertKey, localUntil);
        }

        Duration ttl = Duration.ofSeconds(Math.max(60, cooldownSeconds));
        String redisKey = StreamTopics.OPS_ALERT_COOLDOWN_PREFIX + alertKey;
        if (redisTemplate != null) {
            try {
                Boolean acquired = redisTemplate.opsForValue().setIfAbsent(redisKey, "1", ttl);
                if (acquired != null) {
                    if (Boolean.TRUE.equals(acquired)) {
                        localCooldowns.put(alertKey, now.plus(ttl));
                    }
                    return Boolean.TRUE.equals(acquired);
                }
            } catch (Exception ex) {
                log.warn("Redis unavailable for ops alert cooldown key={}; using local fallback: {}",
                        redisKey, ex.getMessage());
            }
        }
        localCooldowns.put(alertKey, now.plus(ttl));
        return true;
    }

    private DispatchSummary dispatchToChannels(String subject, String body) {
        PulseHubProperties.OpsAlertProperties cfg = properties.opsAlert();
        int attempted = 0;
        int succeeded = 0;
        List<String> notes = new ArrayList<>();

        if (!cfg.webhookUrl().isBlank() && webhookClient != null) {
            attempted++;
            try {
                String channelType = detectWebhookChannelType(cfg.webhookUrl());
                WebhookClient.WebhookSendResult res = webhookClient.sendText(
                        new WebhookClient.WebhookSendCommand(channelType, cfg.webhookUrl(), subject + "\n" + body)
                );
                if (res.delivered()) {
                    succeeded++;
                    notes.add("Webhook(" + channelType + "): 成功");
                } else {
                    notes.add("Webhook(" + channelType + "): 失败(" + res.message() + ")");
                }
            } catch (Exception ex) {
                notes.add("Webhook: 失败(" + ex.getMessage() + ")");
            }
        }

        if (!cfg.email().isBlank() && mailSender != null) {
            attempted++;
            try {
                MailSender.MailSendResult res = mailSender.send(new MailSender.MailMessage(cfg.email(), subject, body));
                if (res.delivered()) {
                    succeeded++;
                    notes.add("Email: 成功");
                } else {
                    notes.add("Email: 失败(" + res.detail() + ")");
                }
            } catch (Exception ex) {
                notes.add("Email: 失败(" + ex.getMessage() + ")");
            }
        }

        String detail = notes.isEmpty() ? "未找到可用投递组件" : String.join("；", notes);
        return new DispatchSummary(attempted, succeeded, detail);
    }

    static String detectWebhookChannelType(String webhookUrl) {
        try {
            String host = URI.create(webhookUrl.trim()).getHost();
            if (host != null) {
                String lower = host.toLowerCase(Locale.ROOT);
                if (lower.contains("dingtalk")) {
                    return "dingtalk";
                }
                if (lower.contains("weixin.qq.com")) {
                    return "wecom";
                }
            }
        } catch (Exception ignored) {
            // Fall through to default feishu text envelope
        }
        return "feishu";
    }

    private record AlertCandidate(String key, String title, String body) {
    }

    private record DispatchSummary(int attempted, int succeeded, String detail) {
    }
}
