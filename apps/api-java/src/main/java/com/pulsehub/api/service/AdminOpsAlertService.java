package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AdminOpsAlertConfigPayload;
import com.pulsehub.api.api.dto.AdminOpsAlertConfigUpdateRequest;
import com.pulsehub.api.api.dto.AdminOpsAlertTestPayload;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload.WorkerHeartbeatStatus;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.OpsAlertConfigDocument;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.notification.WebhookClient;
import com.pulsehub.api.notification.WebhookUrlValidator;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.SecretBox;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Operational alert runtime config manager, scheduled evaluator & test dispatcher
 * with Redis/local cooldown deduplication.
 * Persists singleton runtime config in MongoDB ({@code ops_alert_config/_id="default"})
 * with AES-256-GCM encryption and falls back to env properties when fields are unset.
 */
@Service
public class AdminOpsAlertService {

    public static final String COLLECTION_CONFIG = OpsAlertConfigDocument.COLLECTION;
    public static final String DEFAULT_CONFIG_ID = OpsAlertConfigDocument.DEFAULT_ID;
    public static final String SOURCE_DATABASE = "database";
    public static final String SOURCE_ENV = "env";
    public static final String SOURCE_UNCONFIGURED = "unconfigured";

    public static final int MIN_COOLDOWN_SECONDS = 60;
    public static final int MAX_COOLDOWN_SECONDS = 86_400;
    public static final int MIN_DLQ_ALERT_THRESHOLD = 1;
    public static final int MAX_DLQ_ALERT_THRESHOLD = 10_000;

    private static final int MAX_EMAIL_LENGTH = 254;
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Logger log = LoggerFactory.getLogger(AdminOpsAlertService.class);

    private final PulseHubProperties properties;
    private final MongoTemplate mongoTemplate;
    private final StringRedisTemplate redisTemplate;
    private final WebhookClient webhookClient;
    private final MailSender mailSender;
    private final AdminSystemHealthService systemHealthService;
    private final AdminAuditLogService auditLogService;
    private final SecretBox secretBox;
    private final WebhookUrlValidator webhookUrlValidator;
    private final ConcurrentHashMap<String, Instant> localCooldowns = new ConcurrentHashMap<>();

    @Autowired
    public AdminOpsAlertService(
            PulseHubProperties properties,
            ObjectProvider<MongoTemplate> mongoTemplateProvider,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectProvider<WebhookClient> webhookClientProvider,
            ObjectProvider<MailSender> mailSenderProvider,
            ObjectProvider<AdminSystemHealthService> systemHealthServiceProvider,
            ObjectProvider<AdminAuditLogService> auditLogServiceProvider,
            ObjectProvider<SecretBox> secretBoxProvider,
            ObjectProvider<WebhookUrlValidator> webhookUrlValidatorProvider
    ) {
        this(
                properties,
                mongoTemplateProvider != null ? mongoTemplateProvider.getIfAvailable() : null,
                redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null,
                webhookClientProvider != null ? webhookClientProvider.getIfAvailable() : null,
                mailSenderProvider != null ? mailSenderProvider.getIfAvailable() : null,
                systemHealthServiceProvider != null ? systemHealthServiceProvider.getIfAvailable() : null,
                auditLogServiceProvider != null ? auditLogServiceProvider.getIfAvailable() : null,
                secretBoxProvider != null ? secretBoxProvider.getIfAvailable() : null,
                webhookUrlValidatorProvider != null ? webhookUrlValidatorProvider.getIfAvailable() : null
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
        this(
                properties,
                mongoTemplate,
                redisTemplate,
                webhookClient,
                mailSender,
                systemHealthService,
                auditLogService,
                null,
                null
        );
    }

    public AdminOpsAlertService(
            PulseHubProperties properties,
            MongoTemplate mongoTemplate,
            StringRedisTemplate redisTemplate,
            WebhookClient webhookClient,
            MailSender mailSender,
            AdminSystemHealthService systemHealthService,
            AdminAuditLogService auditLogService,
            SecretBox secretBox,
            WebhookUrlValidator webhookUrlValidator
    ) {
        this.properties = properties;
        this.mongoTemplate = mongoTemplate;
        this.redisTemplate = redisTemplate;
        this.webhookClient = webhookClient;
        this.mailSender = mailSender;
        this.systemHealthService = systemHealthService;
        this.auditLogService = auditLogService;
        this.secretBox = secretBox;
        this.webhookUrlValidator = webhookUrlValidator != null ? webhookUrlValidator : new WebhookUrlValidator(properties);
    }

    public AdminOpsAlertConfigPayload getConfig() {
        return toConfigPayload(findStoredConfig());
    }

    public AdminOpsAlertConfigPayload updateConfig(
            AdminOpsAlertConfigUpdateRequest request,
            AuthenticatedUser admin,
            String actorIp
    ) {
        if (request == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "request body must not be null");
        }
        if (mongoTemplate == null) {
            throw new PulseHubException(ErrorCode.INTERNAL_ERROR, "MongoTemplate unavailable for ops alert config");
        }

        int cooldownSeconds = validateRange(
                request.cooldownSeconds(),
                MIN_COOLDOWN_SECONDS,
                MAX_COOLDOWN_SECONDS,
                "cooldown_seconds"
        );
        int dlqThreshold = validateRange(
                request.dlqAlertThreshold(),
                MIN_DLQ_ALERT_THRESHOLD,
                MAX_DLQ_ALERT_THRESHOLD,
                "dlq_alert_threshold"
        );

        boolean clearWebhook = Boolean.TRUE.equals(request.clearWebhookUrl());
        String rawWebhook = request.webhookUrl() != null ? request.webhookUrl().trim() : "";
        boolean hasNewWebhook = !rawWebhook.isEmpty();
        if (clearWebhook && hasNewWebhook) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "cannot specify both webhook_url and clear_webhook_url");
        }

        boolean clearEmail = Boolean.TRUE.equals(request.clearAlertEmail());
        String rawEmail = request.alertEmail();
        boolean hasNonBlankEmail = rawEmail != null && !rawEmail.isBlank();
        if (clearEmail && hasNonBlankEmail) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "cannot specify both alert_email and clear_alert_email");
        }

        Update update = new Update()
                .set("cooldown_seconds", cooldownSeconds)
                .set("dlq_alert_threshold", dlqThreshold)
                .set("updated_at", Instant.now())
                .set("updated_by", resolveOperatorIdentity(admin))
                .set("schema_version", OpsAlertConfigDocument.SCHEMA_VERSION);

        if (clearWebhook) {
            update.unset("webhook_url_encrypted").unset("webhook_url_masked");
        } else if (hasNewWebhook) {
            String channelType = detectWebhookChannelType(rawWebhook);
            webhookUrlValidator.validate(channelType, rawWebhook);
            SecretBox activeBox = requireSecretBox();
            update.set("webhook_url_encrypted", activeBox.encrypt(rawWebhook));
            update.set("webhook_url_masked", SecretBox.maskTarget(channelType, rawWebhook));
        }

        if (clearEmail || (rawEmail != null && rawEmail.isBlank())) {
            update.unset("alert_email");
        } else if (hasNonBlankEmail) {
            String normalizedEmail = validateEmail(rawEmail);
            update.set("alert_email", normalizedEmail);
        }

        OpsAlertConfigDocument beforeDoc = findStoredConfig();
        AdminOpsAlertConfigPayload beforePayload = toConfigPayload(beforeDoc);

        OpsAlertConfigDocument updatedDoc = mongoTemplate.findAndModify(
                Query.query(Criteria.where("_id").is(DEFAULT_CONFIG_ID)),
                update,
                FindAndModifyOptions.options().upsert(true).returnNew(true),
                OpsAlertConfigDocument.class,
                COLLECTION_CONFIG
        );

        AdminOpsAlertConfigPayload afterPayload = toConfigPayload(updatedDoc);
        if (auditLogService != null && admin != null) {
            auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                    admin,
                    actorIp,
                    "ops.alert_config_update",
                    "ops",
                    "alert_config",
                    null,
                    toAuditSnapshot(beforePayload),
                    toAuditSnapshot(afterPayload)
            ));
        }
        return afterPayload;
    }

    @Scheduled(fixedDelayString = "${pulsehub.ops-alert.poll-delay-ms:120000}")
    public void pollAndAlert() {
        EffectiveDispatchConfig effective = resolveDispatchConfig(findStoredConfig());
        if (!effective.hasAnyChannel()) {
            return;
        }
        evaluateAndDispatchAlerts(effective);
    }

    public List<String> evaluateAndDispatchAlerts() {
        EffectiveDispatchConfig effective = resolveDispatchConfig(findStoredConfig());
        if (!effective.hasAnyChannel()) {
            return List.of();
        }
        return evaluateAndDispatchAlerts(effective);
    }

    private List<String> evaluateAndDispatchAlerts(EffectiveDispatchConfig effective) {
        Instant now = Instant.now();
        PulseHubProperties.OpsAlertProperties envCfg = properties.opsAlert();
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
                if (dlqSize >= effective.dlqThreshold()) {
                    candidates.add(new AlertCandidate(
                            "dlq_backlog",
                            "【PulseHub 运维告警】DLQ 死信队列积压超阈值",
                            "当前 pulse:dlq 长度 " + dlqSize + " 已达到阈值 " + effective.dlqThreshold() + "。"
                    ));
                }
            } catch (Exception ex) {
                log.warn("Ops alert DLQ check failed: {}", ex.getMessage());
            }
        }

        if (systemHealthService != null) {
            WorkerHeartbeatStatus consumer = systemHealthService.readWorkerHeartbeat(
                    "consumer", now, envCfg.workerHeartbeatMaxAgeSeconds()
            );
            if (!consumer.online()) {
                candidates.add(new AlertCandidate(
                        "worker_consumer_offline",
                        "【PulseHub 运维告警】Worker consumer 心跳离线",
                        "pulse:heartbeat:worker:consumer 缺失或超过 " + envCfg.workerHeartbeatMaxAgeSeconds() + " 秒未更新。"
                ));
            }
        }

        List<String> dispatchedKeys = new ArrayList<>();
        for (AlertCandidate candidate : candidates) {
            if (tryAcquireCooldown(candidate.key(), effective.cooldownSeconds())) {
                dispatchToChannels(effective, candidate.title(), candidate.body());
                dispatchedKeys.add(candidate.key());
            }
        }
        return dispatchedKeys;
    }

    public AdminOpsAlertTestPayload sendTestAlert(AuthenticatedUser admin, String actorIp) {
        EffectiveDispatchConfig effective = resolveDispatchConfig(findStoredConfig());
        if (!effective.hasAnyChannel()) {
            return new AdminOpsAlertTestPayload(
                    false,
                    0,
                    0,
                    "未配置运维告警渠道，请先在系统健康面板保存告警配置，或设置 PULSEHUB_OPS_ALERT_WEBHOOK_URL / PULSEHUB_OPS_ALERT_EMAIL"
            );
        }

        String subject = "【PulseHub 运维告警测试】链路连通性验证";
        String body = "管理员 " + (admin != null ? admin.email() : "admin")
                + " 于 " + Instant.now() + " 触发了 PulseHub 运维告警测试消息。";
        DispatchSummary summary = dispatchToChannels(effective, subject, body);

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
        return resolveDispatchConfig(findStoredConfig()).hasAnyChannel();
    }

    static EffectiveHealthAlertSettings resolveHealthAlertSettings(
            MongoTemplate mongoTemplate,
            PulseHubProperties.OpsAlertProperties envProps
    ) {
        boolean envWebhook = !envProps.webhookUrl().isBlank();
        boolean envEmail = !envProps.email().isBlank();
        int cooldown = clampOrFallback(envProps.cooldownSeconds(), MIN_COOLDOWN_SECONDS, MAX_COOLDOWN_SECONDS, 1800);
        int dlqThreshold = clampOrFallback(envProps.dlqThreshold(), MIN_DLQ_ALERT_THRESHOLD, MAX_DLQ_ALERT_THRESHOLD, 10);

        if (mongoTemplate == null) {
            return new EffectiveHealthAlertSettings(envWebhook, envEmail, cooldown, dlqThreshold);
        }
        try {
            Document doc = mongoTemplate.findOne(
                    Query.query(Criteria.where("_id").is(DEFAULT_CONFIG_ID)),
                    Document.class,
                    COLLECTION_CONFIG
            );
            if (doc == null) {
                return new EffectiveHealthAlertSettings(envWebhook, envEmail, cooldown, dlqThreshold);
            }
            boolean dbWebhook = isNonBlank(doc.getString("webhook_url_encrypted"));
            boolean dbEmail = isNonBlank(doc.getString("alert_email"));
            Integer dbCooldown = doc.get("cooldown_seconds") instanceof Number n ? n.intValue() : null;
            Integer dbThreshold = doc.get("dlq_alert_threshold") instanceof Number n ? n.intValue() : null;
            return new EffectiveHealthAlertSettings(
                    dbWebhook || envWebhook,
                    dbEmail || envEmail,
                    dbCooldown != null ? clampOrFallback(dbCooldown, MIN_COOLDOWN_SECONDS, MAX_COOLDOWN_SECONDS, cooldown) : cooldown,
                    dbThreshold != null ? clampOrFallback(dbThreshold, MIN_DLQ_ALERT_THRESHOLD, MAX_DLQ_ALERT_THRESHOLD, dlqThreshold) : dlqThreshold
            );
        } catch (Exception ex) {
            log.debug("Failed to read ops_alert_config for system-health: {}", ex.getMessage());
            return new EffectiveHealthAlertSettings(envWebhook, envEmail, cooldown, dlqThreshold);
        }
    }

    private OpsAlertConfigDocument findStoredConfig() {
        if (mongoTemplate == null) {
            return null;
        }
        return mongoTemplate.findOne(
                Query.query(Criteria.where("_id").is(DEFAULT_CONFIG_ID)),
                OpsAlertConfigDocument.class,
                COLLECTION_CONFIG
        );
    }

    private AdminOpsAlertConfigPayload toConfigPayload(OpsAlertConfigDocument doc) {
        PulseHubProperties.OpsAlertProperties envProps = properties.opsAlert();
        boolean envWebhookAvailable = !envProps.webhookUrl().isBlank();
        boolean envEmailAvailable = !envProps.email().isBlank();

        boolean dbWebhookPresent = doc != null && isNonBlank(doc.webhookUrlEncrypted());
        String webhookSource;
        String webhookMasked;
        String webhookChannelType;
        if (dbWebhookPresent) {
            webhookSource = SOURCE_DATABASE;
            webhookMasked = isNonBlank(doc.webhookUrlMasked()) ? doc.webhookUrlMasked().trim() : "https://.../****";
            webhookChannelType = detectOfficialWebhookChannelType(webhookMasked);
        } else if (envWebhookAvailable) {
            webhookSource = SOURCE_ENV;
            webhookChannelType = detectWebhookChannelType(envProps.webhookUrl());
            webhookMasked = SecretBox.maskTarget(webhookChannelType, envProps.webhookUrl());
        } else {
            webhookSource = SOURCE_UNCONFIGURED;
            webhookChannelType = null;
            webhookMasked = null;
        }

        boolean dbEmailPresent = doc != null && isNonBlank(doc.alertEmail());
        String emailSource;
        String activeEmail;
        if (dbEmailPresent) {
            emailSource = SOURCE_DATABASE;
            activeEmail = doc.alertEmail().trim();
        } else if (envEmailAvailable) {
            emailSource = SOURCE_ENV;
            activeEmail = envProps.email();
        } else {
            emailSource = SOURCE_UNCONFIGURED;
            activeEmail = null;
        }

        boolean dbCooldownPresent = doc != null && doc.cooldownSeconds() != null;
        boolean dbThresholdPresent = doc != null && doc.dlqAlertThreshold() != null;
        int envCooldown = clampOrFallback(envProps.cooldownSeconds(), MIN_COOLDOWN_SECONDS, MAX_COOLDOWN_SECONDS, 1800);
        int envThreshold = clampOrFallback(envProps.dlqThreshold(), MIN_DLQ_ALERT_THRESHOLD, MAX_DLQ_ALERT_THRESHOLD, 10);
        int effectiveCooldown = dbCooldownPresent
                ? clampOrFallback(doc.cooldownSeconds(), MIN_COOLDOWN_SECONDS, MAX_COOLDOWN_SECONDS, envCooldown)
                : envCooldown;
        int effectiveThreshold = dbThresholdPresent
                ? clampOrFallback(doc.dlqAlertThreshold(), MIN_DLQ_ALERT_THRESHOLD, MAX_DLQ_ALERT_THRESHOLD, envThreshold)
                : envThreshold;

        String overallSource;
        if (doc != null && (dbWebhookPresent || dbEmailPresent || dbCooldownPresent || dbThresholdPresent)) {
            overallSource = SOURCE_DATABASE;
        } else if (envWebhookAvailable || envEmailAvailable) {
            overallSource = SOURCE_ENV;
        } else {
            overallSource = SOURCE_UNCONFIGURED;
        }

        return new AdminOpsAlertConfigPayload(
                overallSource,
                !SOURCE_UNCONFIGURED.equals(webhookSource),
                webhookSource,
                webhookChannelType,
                webhookMasked,
                !SOURCE_UNCONFIGURED.equals(emailSource),
                emailSource,
                activeEmail,
                effectiveCooldown,
                effectiveThreshold,
                envWebhookAvailable,
                envEmailAvailable,
                doc != null ? doc.updatedAt() : null,
                doc != null ? doc.updatedBy() : null
        );
    }

    private EffectiveDispatchConfig resolveDispatchConfig(OpsAlertConfigDocument doc) {
        PulseHubProperties.OpsAlertProperties envProps = properties.opsAlert();

        String webhookUrl = "";
        String webhookDecryptError = null;
        if (doc != null && isNonBlank(doc.webhookUrlEncrypted())) {
            try {
                String decrypted = requireSecretBox().decrypt(doc.webhookUrlEncrypted());
                if (isNonBlank(decrypted)) {
                    webhookUrl = decrypted.trim();
                }
            } catch (Exception ex) {
                log.warn("Failed to decrypt ops_alert_config webhook URL: {}", ex.getMessage());
                webhookDecryptError = "凭据解密失败，请重新保存 Webhook 地址";
            }
        } else if (!envProps.webhookUrl().isBlank()) {
            webhookUrl = envProps.webhookUrl();
        }

        String email = (doc != null && isNonBlank(doc.alertEmail()))
                ? doc.alertEmail().trim()
                : envProps.email();

        int envCooldown = clampOrFallback(envProps.cooldownSeconds(), MIN_COOLDOWN_SECONDS, MAX_COOLDOWN_SECONDS, 1800);
        int envThreshold = clampOrFallback(envProps.dlqThreshold(), MIN_DLQ_ALERT_THRESHOLD, MAX_DLQ_ALERT_THRESHOLD, 10);
        int cooldown = (doc != null && doc.cooldownSeconds() != null)
                ? clampOrFallback(doc.cooldownSeconds(), MIN_COOLDOWN_SECONDS, MAX_COOLDOWN_SECONDS, envCooldown)
                : envCooldown;
        int dlqThreshold = (doc != null && doc.dlqAlertThreshold() != null)
                ? clampOrFallback(doc.dlqAlertThreshold(), MIN_DLQ_ALERT_THRESHOLD, MAX_DLQ_ALERT_THRESHOLD, envThreshold)
                : envThreshold;

        return new EffectiveDispatchConfig(webhookUrl, webhookDecryptError, email, cooldown, dlqThreshold);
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

        Duration ttl = Duration.ofSeconds(Math.max(MIN_COOLDOWN_SECONDS, cooldownSeconds));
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

    private DispatchSummary dispatchToChannels(EffectiveDispatchConfig cfg, String subject, String body) {
        int attempted = 0;
        int succeeded = 0;
        List<String> notes = new ArrayList<>();

        if (cfg.webhookDecryptError() != null) {
            attempted++;
            notes.add("Webhook: 失败(" + cfg.webhookDecryptError() + ")");
        } else if (!cfg.webhookUrl().isBlank() && webhookClient != null) {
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

    private SecretBox requireSecretBox() {
        return secretBox != null ? secretBox : new SecretBox(properties);
    }

    private static Map<String, Object> toAuditSnapshot(AdminOpsAlertConfigPayload payload) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("source", payload.source());
        snapshot.put("webhook_configured", payload.webhookConfigured());
        snapshot.put("webhook_source", payload.webhookSource());
        snapshot.put("webhook_url_masked", payload.webhookUrlMasked());
        snapshot.put("email_configured", payload.emailConfigured());
        snapshot.put("email_source", payload.emailSource());
        snapshot.put("alert_email", payload.alertEmail());
        snapshot.put("cooldown_seconds", payload.cooldownSeconds());
        snapshot.put("dlq_alert_threshold", payload.dlqAlertThreshold());
        return snapshot;
    }

    private static String validateEmail(String rawEmail) {
        String trimmed = rawEmail.trim();
        if (trimmed.length() > MAX_EMAIL_LENGTH || !EMAIL_PATTERN.matcher(trimmed).matches()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid alert_email format");
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    private static int validateRange(Integer value, int min, int max, String fieldName) {
        if (value == null || value < min || value > max) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    fieldName + " must be between " + min + " and " + max
            );
        }
        return value;
    }

    private static int clampOrFallback(int value, int min, int max, int fallback) {
        if (value <= 0) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static String resolveOperatorIdentity(AuthenticatedUser admin) {
        if (admin == null) {
            return "admin";
        }
        if (admin.email() != null && !admin.email().isBlank()) {
            return admin.email();
        }
        if (admin.userId() != null && !admin.userId().isBlank()) {
            return admin.userId();
        }
        return "admin";
    }

    private static boolean isNonBlank(String value) {
        return value != null && !value.isBlank();
    }

    static String detectWebhookChannelType(String webhookUrl) {
        String official = detectOfficialWebhookChannelType(webhookUrl);
        return official != null ? official : "feishu";
    }

    private static String detectOfficialWebhookChannelType(String webhookUrl) {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            return null;
        }
        try {
            String host = URI.create(webhookUrl.trim()).getHost();
            if (host == null || host.isBlank()) {
                return null;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            if ("open.feishu.cn".equals(lower) || "open.larksuite.com".equals(lower)) {
                return "feishu";
            }
            if ("oapi.dingtalk.com".equals(lower)) {
                return "dingtalk";
            }
            if ("qyapi.weixin.qq.com".equals(lower)) {
                return "wecom";
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    record EffectiveHealthAlertSettings(
            boolean webhookConfigured,
            boolean emailConfigured,
            int cooldownSeconds,
            int dlqThreshold
    ) {
    }

    private record EffectiveDispatchConfig(
            String webhookUrl,
            String webhookDecryptError,
            String email,
            int cooldownSeconds,
            int dlqThreshold
    ) {
        boolean hasAnyChannel() {
            return webhookDecryptError != null || !webhookUrl.isBlank() || !email.isBlank();
        }
    }

    private record AlertCandidate(String key, String title, String body) {
    }

    private record DispatchSummary(int attempted, int succeeded, String detail) {
    }
}
