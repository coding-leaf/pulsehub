package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.MongoDatabase;
import com.pulsehub.api.api.dto.AdminAuditLogItem;
import com.pulsehub.api.api.dto.AdminOpsAlertConfigPayload;
import com.pulsehub.api.api.dto.AdminOpsAlertConfigUpdateRequest;
import com.pulsehub.api.api.dto.AdminOpsAlertTestPayload;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload;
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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class AdminOpsAlertConfigServiceTest {

    private static final AuthenticatedUser ADMIN = new AuthenticatedUser(
            "usr_admin", "admin@pulsehub.local", "admin", "pro"
    );

    private static final String FEISHU_SECRET = "secret-token-feishu-9988";
    private static final String FEISHU_URL = "https://open.feishu.cn/open-apis/bot/v2/hook/" + FEISHU_SECRET;
    private static final String DINGTALK_SECRET = "secret-token-ding-7766";
    private static final String DINGTALK_URL = "https://oapi.dingtalk.com/robot/send?access_token=" + DINGTALK_SECRET;
    private static final String WECOM_URL = "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=secret-wecom-5544";

    private static PulseHubProperties buildProps(String envWebhook, String envEmail, int cooldown, int dlqThreshold) {
        return new PulseHubProperties(
                "0.1.0",
                "test",
                "mongodb+redis+qdrant",
                "http://127.0.0.1:8080",
                "http://127.0.0.1:5173",
                List.of("http://127.0.0.1:5173"),
                new PulseHubProperties.SecurityProperties(
                        "test-jwt-secret-key-32-bytes-minimum", 86400L, "test-enc-secret-32-bytes-minimum!", "", ""
                ),
                null,
                new PulseHubProperties.WebhookProperties(false),
                null,
                null,
                new PulseHubProperties.OpsAlertProperties(envWebhook, envEmail, cooldown, dlqThreshold, 120, 120000L)
        );
    }

    @Test
    void getConfigFallsBackToEnvAndNeverExposesPlaintextWebhook() {
        PulseHubProperties props = buildProps(FEISHU_URL, "env-ops@example.com", 1800, 10);
        MongoTemplate mongo = mock(MongoTemplate.class);
        when(mongo.findOne(any(Query.class), eq(OpsAlertConfigDocument.class), eq(OpsAlertConfigDocument.COLLECTION)))
                .thenReturn(null);

        SecretBox secretBox = new SecretBox(props);
        AdminOpsAlertService service = new AdminOpsAlertService(
                props, mongo, null, null, null, null, null, secretBox, new WebhookUrlValidator(props)
        );

        AdminOpsAlertConfigPayload cfg = service.getConfig();
        assertThat(cfg.source()).isEqualTo("env");
        assertThat(cfg.webhookConfigured()).isTrue();
        assertThat(cfg.webhookSource()).isEqualTo("env");
        assertThat(cfg.webhookChannelType()).isEqualTo("feishu");
        assertThat(cfg.webhookUrlMasked()).contains("open.feishu.cn").endsWith("9988");
        assertThat(cfg.webhookUrlMasked()).doesNotContain(FEISHU_SECRET);
        assertThat(cfg.emailConfigured()).isTrue();
        assertThat(cfg.emailSource()).isEqualTo("env");
        assertThat(cfg.alertEmail()).isEqualTo("env-ops@example.com");
        assertThat(cfg.cooldownSeconds()).isEqualTo(1800);
        assertThat(cfg.dlqAlertThreshold()).isEqualTo(10);
        assertThat(cfg.envWebhookFallbackAvailable()).isTrue();
        assertThat(cfg.envEmailFallbackAvailable()).isTrue();
        assertThat(cfg.updatedAt()).isNull();
        assertThat(cfg.updatedBy()).isNull();
    }

    @Test
    void getConfigReportsUnconfiguredWhenNoDbAndNoEnv() {
        PulseHubProperties props = buildProps("", "", 1800, 10);
        MongoTemplate mongo = mock(MongoTemplate.class);
        when(mongo.findOne(any(Query.class), eq(OpsAlertConfigDocument.class), eq(OpsAlertConfigDocument.COLLECTION)))
                .thenReturn(null);

        AdminOpsAlertService service = new AdminOpsAlertService(
                props, mongo, null, null, null, null, null, new SecretBox(props), new WebhookUrlValidator(props)
        );

        AdminOpsAlertConfigPayload cfg = service.getConfig();
        assertThat(cfg.source()).isEqualTo("unconfigured");
        assertThat(cfg.webhookConfigured()).isFalse();
        assertThat(cfg.webhookSource()).isEqualTo("unconfigured");
        assertThat(cfg.webhookChannelType()).isNull();
        assertThat(cfg.webhookUrlMasked()).isNull();
        assertThat(cfg.emailConfigured()).isFalse();
        assertThat(cfg.emailSource()).isEqualTo("unconfigured");
        assertThat(cfg.alertEmail()).isNull();
        assertThat(cfg.envWebhookFallbackAvailable()).isFalse();
        assertThat(cfg.envEmailFallbackAvailable()).isFalse();
    }

    @Test
    void updateConfigEncryptsWebhookMasksResponseAndRecordsSafeAuditLog() {
        PulseHubProperties props = buildProps("", "", 1800, 10);
        SecretBox secretBox = new SecretBox(props);
        MongoTemplate mongo = mock(MongoTemplate.class);
        AdminAuditLogService auditLogService = mock(AdminAuditLogService.class);

        when(mongo.findOne(any(Query.class), eq(OpsAlertConfigDocument.class), eq(OpsAlertConfigDocument.COLLECTION)))
                .thenReturn(null);

        ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.forClass(Update.class);
        when(mongo.findAndModify(
                any(Query.class),
                updateCaptor.capture(),
                any(FindAndModifyOptions.class),
                eq(OpsAlertConfigDocument.class),
                eq(OpsAlertConfigDocument.COLLECTION)
        )).thenAnswer(inv -> {
            Update u = inv.getArgument(1);
            Document set = u.getUpdateObject().get("$set", Document.class);
            return new OpsAlertConfigDocument(
                    "default",
                    set.getString("webhook_url_encrypted"),
                    set.getString("webhook_url_masked"),
                    set.getString("alert_email"),
                    set.getInteger("cooldown_seconds"),
                    set.getInteger("dlq_alert_threshold"),
                    Instant.now(),
                    set.getString("updated_by"),
                    set.getString("schema_version")
            );
        });

        AdminOpsAlertService service = new AdminOpsAlertService(
                props, mongo, null, null, null, null, auditLogService, secretBox, new WebhookUrlValidator(props)
        );

        AdminOpsAlertConfigPayload updated = service.updateConfig(
                new AdminOpsAlertConfigUpdateRequest(WECOM_URL, false, "OPS@Example.COM", false, 300, 5),
                ADMIN,
                "10.0.0.8"
        );

        Document setDoc = updateCaptor.getValue().getUpdateObject().get("$set", Document.class);
        String encrypted = setDoc.getString("webhook_url_encrypted");
        assertThat(encrypted).startsWith("v1:").doesNotContain("secret-wecom-5544");
        assertThat(secretBox.decrypt(encrypted)).isEqualTo(WECOM_URL);
        assertThat(setDoc.getString("alert_email")).isEqualTo("ops@example.com");
        assertThat(setDoc.getInteger("cooldown_seconds")).isEqualTo(300);
        assertThat(setDoc.getInteger("dlq_alert_threshold")).isEqualTo(5);

        assertThat(updated.source()).isEqualTo("database");
        assertThat(updated.webhookSource()).isEqualTo("database");
        assertThat(updated.webhookChannelType()).isEqualTo("wecom");
        assertThat(updated.webhookUrlMasked()).contains("qyapi.weixin.qq.com").endsWith("5544");
        assertThat(updated.webhookUrlMasked()).doesNotContain("secret-wecom-5544");
        assertThat(updated.alertEmail()).isEqualTo("ops@example.com");
        assertThat(updated.updatedBy()).isEqualTo("admin@pulsehub.local");

        ArgumentCaptor<AdminAuditLogService.AuditEntryInput> auditCaptor =
                ArgumentCaptor.forClass(AdminAuditLogService.AuditEntryInput.class);
        verify(auditLogService).record(auditCaptor.capture());
        AdminAuditLogService.AuditEntryInput entry = auditCaptor.getValue();
        assertThat(entry.action()).isEqualTo("ops.alert_config_update");
        assertThat(entry.targetType()).isEqualTo("ops");
        assertThat(entry.targetId()).isEqualTo("alert_config");
        assertThat(entry.actorIp()).isEqualTo("10.0.0.8");
        assertThat(String.valueOf(entry.after())).doesNotContain("secret-wecom-5544");
        assertThat(entry.after()).doesNotContainKeys("webhook_url", "webhook_url_encrypted");
    }

    @Test
    void updateConfigRejectsSsrfInvalidUrlsEmailsAndOutOfRangeNumbers() {
        PulseHubProperties props = buildProps("", "", 1800, 10);
        MongoTemplate mongo = mock(MongoTemplate.class);
        AdminAuditLogService auditLogService = mock(AdminAuditLogService.class);
        AdminOpsAlertService service = new AdminOpsAlertService(
                props, mongo, null, null, null, null, auditLogService, new SecretBox(props), new WebhookUrlValidator(props)
        );

        List<AdminOpsAlertConfigUpdateRequest> badRequests = List.of(
                new AdminOpsAlertConfigUpdateRequest("http://open.feishu.cn/open-apis/bot/v2/hook/abc", false, null, false, 300, 10),
                new AdminOpsAlertConfigUpdateRequest("https://127.0.0.1/hook", false, null, false, 300, 10),
                new AdminOpsAlertConfigUpdateRequest("https://169.254.169.254/latest/meta-data", false, null, false, 300, 10),
                new AdminOpsAlertConfigUpdateRequest("https://localhost/hook", false, null, false, 300, 10),
                new AdminOpsAlertConfigUpdateRequest("https://evil.example.com/hook", false, null, false, 300, 10),
                new AdminOpsAlertConfigUpdateRequest("https://open.feishu.cn.evil.com/hook", false, null, false, 300, 10),
                new AdminOpsAlertConfigUpdateRequest("https://user:pass@open.feishu.cn/open-apis/bot/v2/hook/abc", false, null, false, 300, 10),
                new AdminOpsAlertConfigUpdateRequest(null, false, "not-an-email", false, 300, 10),
                new AdminOpsAlertConfigUpdateRequest(null, false, null, false, 59, 10),
                new AdminOpsAlertConfigUpdateRequest(null, false, null, false, 86401, 10),
                new AdminOpsAlertConfigUpdateRequest(null, false, null, false, 300, 0),
                new AdminOpsAlertConfigUpdateRequest(null, false, null, false, 300, 10001),
                new AdminOpsAlertConfigUpdateRequest(FEISHU_URL, true, null, false, 300, 10),
                new AdminOpsAlertConfigUpdateRequest(null, false, "ops@example.com", true, 300, 10)
        );

        for (AdminOpsAlertConfigUpdateRequest bad : badRequests) {
            assertThatThrownBy(() -> service.updateConfig(bad, ADMIN, "127.0.0.1"))
                    .isInstanceOf(PulseHubException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.BAD_REQUEST);
        }
        verify(mongo, never()).findAndModify(any(), any(), any(), eq(OpsAlertConfigDocument.class), any());
        verify(auditLogService, never()).record(any());
    }

    @Test
    void updateConfigBlankWebhookKeepsExistingAndClearUnsetsToEnvFallback() {
        PulseHubProperties props = buildProps(FEISHU_URL, "env@example.com", 1800, 10);
        SecretBox secretBox = new SecretBox(props);
        String encDing = secretBox.encrypt(DINGTALK_URL);
        OpsAlertConfigDocument existing = new OpsAlertConfigDocument(
                "default", encDing, SecretBox.maskTarget("dingtalk", DINGTALK_URL),
                "db@example.com", 600, 5, Instant.now(), "admin@pulsehub.local", "1.0"
        );

        MongoTemplate mongo = mock(MongoTemplate.class);
        when(mongo.findOne(any(Query.class), eq(OpsAlertConfigDocument.class), eq(OpsAlertConfigDocument.COLLECTION)))
                .thenReturn(existing);

        ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.forClass(Update.class);
        when(mongo.findAndModify(
                any(Query.class),
                updateCaptor.capture(),
                any(FindAndModifyOptions.class),
                eq(OpsAlertConfigDocument.class),
                eq(OpsAlertConfigDocument.COLLECTION)
        )).thenReturn(existing);

        AdminOpsAlertService service = new AdminOpsAlertService(
                props, mongo, null, null, null, null, null, secretBox, new WebhookUrlValidator(props)
        );

        // Blank webhook + null email -> keep both untouched
        service.updateConfig(new AdminOpsAlertConfigUpdateRequest("   ", false, null, false, 900, 8), ADMIN, "127.0.0.1");
        Document keepUpdate = updateCaptor.getAllValues().get(0).getUpdateObject();
        Document keepSet = keepUpdate.get("$set", Document.class);
        assertThat(keepSet).doesNotContainKeys("webhook_url_encrypted", "webhook_url_masked", "alert_email");
        assertThat(keepUpdate.containsKey("$unset")).isFalse();

        // Explicit clear_webhook_url=true + empty alert_email="" -> unset all three
        service.updateConfig(new AdminOpsAlertConfigUpdateRequest(null, true, "", false, 900, 8), ADMIN, "127.0.0.1");
        Document unsetDoc = updateCaptor.getAllValues().get(1).getUpdateObject().get("$unset", Document.class);
        assertThat(unsetDoc).containsKeys("webhook_url_encrypted", "webhook_url_masked", "alert_email");
    }

    @Test
    @SuppressWarnings("unchecked")
    void runtimeDbConfigTakesImmediateEffectInTestAlertAndDlqEvaluation() {
        PulseHubProperties props = buildProps(FEISHU_URL, "env@example.com", 1800, 10);
        SecretBox secretBox = new SecretBox(props);
        AtomicReference<OpsAlertConfigDocument> store = new AtomicReference<>(new OpsAlertConfigDocument(
                "default",
                secretBox.encrypt(DINGTALK_URL),
                SecretBox.maskTarget("dingtalk", DINGTALK_URL),
                "runtime@example.com",
                120,
                2,
                Instant.now(),
                "admin@pulsehub.local",
                "1.0"
        ));

        MongoTemplate mongo = mock(MongoTemplate.class);
        when(mongo.findOne(any(Query.class), eq(OpsAlertConfigDocument.class), eq(OpsAlertConfigDocument.COLLECTION)))
                .thenAnswer(inv -> store.get());
        when(mongo.findOne(any(Query.class), eq(Document.class), eq(AdminAiBillingService.COLLECTION_DAILY)))
                .thenReturn(null);
        when(mongo.findOne(any(Query.class), eq(Document.class), eq(AdminAiBillingService.COLLECTION_CONFIG)))
                .thenReturn(null);
        when(mongo.count(any(Query.class), eq("pipeline_runs"))).thenReturn(0L);

        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(redis.opsForStream()).thenReturn(streamOps);
        when(streamOps.size(StreamTopics.DLQ)).thenReturn(2L);
        when(valueOps.setIfAbsent(eq(StreamTopics.OPS_ALERT_COOLDOWN_PREFIX + "dlq_backlog"), eq("1"), any(Duration.class)))
                .thenReturn(true);

        WebhookClient webhookClient = mock(WebhookClient.class);
        when(webhookClient.sendText(any())).thenReturn(new WebhookClient.WebhookSendResult(true, "ok"));
        MailSender mailSender = mock(MailSender.class);
        when(mailSender.send(any())).thenReturn(new MailSender.MailSendResult(true, "sent"));

        AdminOpsAlertService service = new AdminOpsAlertService(
                props, mongo, redis, webhookClient, mailSender, null, null, secretBox, new WebhookUrlValidator(props)
        );

        // DLQ size 2 hits DB threshold 2 (below env threshold 10) and uses DB cooldown 120s (not env 1800s)
        assertThat(service.evaluateAndDispatchAlerts()).containsExactly("dlq_backlog");
        verify(valueOps).setIfAbsent(StreamTopics.OPS_ALERT_COOLDOWN_PREFIX + "dlq_backlog", "1", Duration.ofSeconds(120));

        // Test alert uses decrypted DB DingTalk URL + DB email immediately
        AdminOpsAlertTestPayload testPayload = service.sendTestAlert(ADMIN, "127.0.0.1");
        assertThat(testPayload.sent()).isTrue();
        ArgumentCaptor<WebhookClient.WebhookSendCommand> whCaptor = ArgumentCaptor.forClass(WebhookClient.WebhookSendCommand.class);
        verify(webhookClient, org.mockito.Mockito.times(2)).sendText(whCaptor.capture());
        assertThat(whCaptor.getValue().channelType()).isEqualTo("dingtalk");
        assertThat(whCaptor.getValue().targetUrl()).isEqualTo(DINGTALK_URL);

        ArgumentCaptor<MailSender.MailMessage> mailCaptor = ArgumentCaptor.forClass(MailSender.MailMessage.class);
        verify(mailSender, org.mockito.Mockito.times(2)).send(mailCaptor.capture());
        assertThat(mailCaptor.getValue().to()).isEqualTo("runtime@example.com");
    }

    @Test
    void corruptedEncryptedWebhookFailsClosedWithoutLeakingCiphertext() {
        PulseHubProperties props = buildProps("", "", 1800, 10);
        MongoTemplate mongo = mock(MongoTemplate.class);
        when(mongo.findOne(any(Query.class), eq(OpsAlertConfigDocument.class), eq(OpsAlertConfigDocument.COLLECTION)))
                .thenReturn(new OpsAlertConfigDocument(
                        "default", "v1:not-valid-base64-cipher!!!", "https://open.feishu.cn/.../****0000",
                        null, 600, 5, Instant.now(), "admin@pulsehub.local", "1.0"
                ));

        AdminOpsAlertService service = new AdminOpsAlertService(
                props, mongo, null, mock(WebhookClient.class), null, null, null, new SecretBox(props), new WebhookUrlValidator(props)
        );

        AdminOpsAlertTestPayload res = service.sendTestAlert(ADMIN, "127.0.0.1");
        assertThat(res.sent()).isFalse();
        assertThat(res.channelsAttempted()).isEqualTo(1);
        assertThat(res.channelsSucceeded()).isZero();
        assertThat(res.detail()).contains("凭据解密失败").doesNotContain("not-valid-base64");
    }

    @Test
    void auditLogServiceStripsWebhookSecretKeys() {
        AdminAuditLogService auditService = new AdminAuditLogService(null);
        AdminAuditLogItem item = auditService.record(new AdminAuditLogService.AuditEntryInput(
                ADMIN,
                "127.0.0.1",
                "ops.alert_config_update",
                "ops",
                "alert_config",
                null,
                null,
                Map.of(
                        "webhook_url", FEISHU_URL,
                        "webhook_url_encrypted", "v1:secret-cipher",
                        "webhook_url_masked", "https://open.feishu.cn/.../****9988"
                )
        ));
        assertThat(item.after()).containsOnlyKeys("webhook_url_masked");
    }

    @Test
    @SuppressWarnings("unchecked")
    void systemHealthReflectsRuntimeOpsAlertConfigOverrides() {
        PulseHubProperties props = buildProps("", "", 1800, 10);
        MongoTemplate mongo = mock(MongoTemplate.class);
        MongoDatabase mongoDb = mock(MongoDatabase.class);
        when(mongo.getDb()).thenReturn(mongoDb);
        when(mongoDb.runCommand(any(Document.class))).thenReturn(new Document("ok", 1));
        when(mongo.findOne(any(Query.class), eq(Document.class), eq(OpsAlertConfigDocument.COLLECTION)))
                .thenReturn(new Document()
                        .append("_id", "default")
                        .append("webhook_url_encrypted", "v1:cipher")
                        .append("alert_email", "ops@example.com")
                        .append("cooldown_seconds", 240)
                        .append("dlq_alert_threshold", 3));
        when(mongo.findOne(any(Query.class), eq(Document.class), eq(AdminAiBillingService.COLLECTION_DAILY)))
                .thenReturn(null);
        when(mongo.findOne(any(Query.class), eq(Document.class), eq(AdminAiBillingService.COLLECTION_CONFIG)))
                .thenReturn(null);
        when(mongo.count(any(Query.class), eq("pipeline_runs"))).thenReturn(0L);

        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        when(redis.execute(any(RedisCallback.class))).thenReturn("PONG");
        when(redis.opsForValue()).thenReturn(valueOps);
        when(redis.opsForStream()).thenReturn(streamOps);
        String freshTs = Instant.now().minusSeconds(5).toString();
        when(valueOps.get(any(String.class)))
                .thenReturn("{\"role\":\"consumer\",\"consumer\":\"w1\",\"updated_at\":\"" + freshTs + "\"}");
        when(streamOps.size(any(String.class))).thenReturn(0L);
        when(streamOps.size(StreamTopics.DLQ)).thenReturn(3L);

        AdminSystemHealthPayload health = new AdminSystemHealthService(props, mongo, redis, new ObjectMapper())
                .getSystemHealth();

        assertThat(health.alerts().webhookConfigured()).isTrue();
        assertThat(health.alerts().emailConfigured()).isTrue();
        assertThat(health.alerts().cooldownSeconds()).isEqualTo(240);
        assertThat(health.alerts().activeWarnings()).anyMatch(w -> w.contains("3 >= 3"));
    }
}
