package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.MongoDatabase;
import com.pulsehub.api.api.dto.AdminDlqBatchDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqBatchReplayPayload;
import com.pulsehub.api.api.dto.AdminDlqDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqListPayload;
import com.pulsehub.api.api.dto.AdminOpsAlertTestPayload;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload;
import com.pulsehub.api.api.dto.HealthResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.messaging.OpsCommandPublisher;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.notification.WebhookClient;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Range;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class AdminObservabilityAndOpsSuiteTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private static PulseHubProperties buildProps(String webhookUrl, String email, int dlqThreshold) {
        return new PulseHubProperties(
                "0.1.0",
                "test",
                "mongodb+redis+qdrant",
                "http://127.0.0.1:8080",
                "http://127.0.0.1:5173",
                List.of("http://127.0.0.1:5173"),
                new PulseHubProperties.SecurityProperties("test-jwt-secret-key-32-bytes-minimum", 86400L, "", "", ""),
                null,
                null,
                null,
                null,
                new PulseHubProperties.OpsAlertProperties(webhookUrl, email, 1800, dlqThreshold, 120, 120000L)
        );
    }

    @Test
    @SuppressWarnings("unchecked")
    void healthServiceProbesMongoAndRedisForUpDegradedAndUnknown() {
        PulseHubProperties props = buildProps("", "", 10);

        // No beans -> UNKNOWN dependencies, overall UP
        HealthResponse offline = new HealthService(props).getHealth();
        assertThat(offline.status()).isEqualTo("UP");
        assertThat(offline.dependencies()).containsEntry("mongo", "UNKNOWN").containsEntry("redis", "UNKNOWN");

        // Both healthy -> UP
        MongoTemplate mongo = mock(MongoTemplate.class);
        MongoDatabase mongoDb = mock(MongoDatabase.class);
        when(mongo.getDb()).thenReturn(mongoDb);
        when(mongoDb.runCommand(any(Document.class))).thenReturn(new Document("ok", 1));

        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisCallback.class))).thenReturn("PONG");

        HealthResponse up = new HealthService(props, mongo, redis).getHealth();
        assertThat(up.status()).isEqualTo("UP");
        assertThat(up.dependencies()).containsEntry("mongo", "UP").containsEntry("redis", "UP");

        // Mongo down -> DEGRADED
        when(mongoDb.runCommand(any(Document.class))).thenThrow(new RuntimeException("mongo unreachable"));
        HealthResponse degraded = new HealthService(props, mongo, redis).getHealth();
        assertThat(degraded.status()).isEqualTo("DEGRADED");
        assertThat(degraded.dependencies()).containsEntry("mongo", "DOWN").containsEntry("redis", "UP");
    }

    @Test
    @SuppressWarnings("unchecked")
    void adminSystemHealthServiceAggregatesDependenciesWorkersStreamsAndWarnings() {
        PulseHubProperties props = buildProps("https://open.feishu.cn/open-apis/bot/v2/hook/abc", "ops@example.com", 5);
        MongoTemplate mongo = mock(MongoTemplate.class);
        MongoDatabase mongoDb = mock(MongoDatabase.class);
        when(mongo.getDb()).thenReturn(mongoDb);
        when(mongoDb.runCommand(any(Document.class))).thenReturn(new Document("ok", 1));
        when(mongo.findOne(any(Query.class), eq(Document.class), anyString())).thenReturn(null);
        when(mongo.count(any(Query.class), eq("pipeline_runs"))).thenReturn(0L);

        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        when(redis.execute(any(RedisCallback.class))).thenReturn("PONG");
        when(redis.opsForValue()).thenReturn(valueOps);
        when(redis.opsForStream()).thenReturn(streamOps);

        String freshTs = Instant.now().minusSeconds(10).toString();
        when(valueOps.get(StreamTopics.WORKER_HEARTBEAT_PREFIX + "consumer"))
                .thenReturn("{\"role\":\"consumer\",\"consumer\":\"worker-1\",\"updated_at\":\"" + freshTs + "\"}");
        when(valueOps.get(StreamTopics.WORKER_HEARTBEAT_PREFIX + "scheduler"))
                .thenReturn("{\"role\":\"scheduler\",\"consumer\":\"sched-1\",\"updated_at\":\"" + freshTs + "\"}");
        when(streamOps.size(anyString())).thenReturn(2L);
        PendingMessagesSummary pendingSummary = mock(PendingMessagesSummary.class);
        when(pendingSummary.getTotalPendingMessages()).thenReturn(1L);
        when(streamOps.pending(anyString(), anyString())).thenReturn(pendingSummary);

        AdminSystemHealthService service = new AdminSystemHealthService(props, mongo, redis, objectMapper);
        AdminSystemHealthPayload healthy = service.getSystemHealth();

        assertThat(healthy.overallStatus()).isEqualTo("UP");
        assertThat(healthy.dependencies().get("mongo").status()).isEqualTo("UP");
        assertThat(healthy.dependencies().get("redis").status()).isEqualTo("UP");
        assertThat(healthy.workers()).hasSize(2);
        assertThat(healthy.workers()).allMatch(AdminSystemHealthPayload.WorkerHeartbeatStatus::online);
        assertThat(healthy.streams()).hasSize(7);
        assertThat(healthy.streams()).extracting(AdminSystemHealthPayload.StreamBacklogStatus::stream)
                .contains(StreamTopics.SUMMARY_COMPLETED);
        assertThat(healthy.streams().get(0).length()).isEqualTo(2L);
        assertThat(healthy.streams().get(0).pending()).isEqualTo(1L);
        assertThat(healthy.alerts().webhookConfigured()).isTrue();
        assertThat(healthy.alerts().emailConfigured()).isTrue();
        assertThat(healthy.alerts().activeWarnings()).isEmpty();

        // Now simulate offline consumer + DLQ >= threshold -> DEGRADED with warnings
        when(valueOps.get(StreamTopics.WORKER_HEARTBEAT_PREFIX + "consumer")).thenReturn(null);
        when(streamOps.size(StreamTopics.DLQ)).thenReturn(7L);
        AdminSystemHealthPayload degraded = service.getSystemHealth();
        assertThat(degraded.overallStatus()).isEqualTo("DEGRADED");
        assertThat(degraded.alerts().activeWarnings()).hasSizeGreaterThanOrEqualTo(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void adminOpsAlertServiceEnforcesCooldownAndDeliversTestAlerts() {
        AuthenticatedUser admin = new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro");

        // Unconfigured -> no-op
        PulseHubProperties emptyProps = buildProps("", "", 10);
        AdminOpsAlertService unconfigured = new AdminOpsAlertService(
                emptyProps, (MongoTemplate) null, null, null, null, null, null
        );
        assertThat(unconfigured.evaluateAndDispatchAlerts()).isEmpty();
        AdminOpsAlertTestPayload noChannels = unconfigured.sendTestAlert(admin, "127.0.0.1");
        assertThat(noChannels.sent()).isFalse();
        assertThat(noChannels.channelsAttempted()).isZero();

        // Configured webhook + email
        PulseHubProperties cfgProps = buildProps(
                "https://oapi.dingtalk.com/robot/send?access_token=test123",
                "ops@example.com",
                5
        );
        MongoTemplate mongo = mock(MongoTemplate.class);
        when(mongo.findOne(any(Query.class), eq(Document.class), eq(AdminAiBillingService.COLLECTION_DAILY)))
                .thenReturn(new Document("circuit_open", true));
        when(mongo.findOne(any(Query.class), eq(Document.class), eq(AdminAiBillingService.COLLECTION_CONFIG)))
                .thenReturn(null);
        when(mongo.count(any(Query.class), eq("pipeline_runs"))).thenReturn(0L);

        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(redis.opsForStream()).thenReturn(streamOps);
        when(streamOps.size(StreamTopics.DLQ)).thenReturn(0L);
        when(valueOps.setIfAbsent(eq(StreamTopics.OPS_ALERT_COOLDOWN_PREFIX + "ai_circuit_or_stop"), eq("1"), any(Duration.class)))
                .thenReturn(true, false);

        WebhookClient webhookClient = mock(WebhookClient.class);
        when(webhookClient.sendText(any())).thenReturn(new WebhookClient.WebhookSendResult(true, "ok"));
        MailSender mailSender = mock(MailSender.class);
        when(mailSender.send(any())).thenReturn(new MailSender.MailSendResult(true, "sent"));
        AdminAuditLogService auditLogService = mock(AdminAuditLogService.class);

        AdminOpsAlertService alertService = new AdminOpsAlertService(
                cfgProps, mongo, redis, webhookClient, mailSender, null, auditLogService
        );

        // First evaluation dispatches once; second is suppressed by cooldown
        assertThat(alertService.evaluateAndDispatchAlerts()).containsExactly("ai_circuit_or_stop");
        assertThat(alertService.evaluateAndDispatchAlerts()).isEmpty();
        verify(webhookClient, times(1)).sendText(any());
        verify(mailSender, times(1)).send(any());

        // Manual test alert bypasses cooldown and audits ops.alert_test
        AdminOpsAlertTestPayload testResult = alertService.sendTestAlert(admin, "127.0.0.1");
        assertThat(testResult.sent()).isTrue();
        assertThat(testResult.channelsAttempted()).isEqualTo(2);
        assertThat(testResult.channelsSucceeded()).isEqualTo(2);
        assertThat(AdminOpsAlertService.detectWebhookChannelType("https://oapi.dingtalk.com/robot/send")).isEqualTo("dingtalk");
        assertThat(AdminOpsAlertService.detectWebhookChannelType("https://qyapi.weixin.qq.com/cgi-bin/webhook")).isEqualTo("wecom");
        assertThat(AdminOpsAlertService.detectWebhookChannelType("https://open.feishu.cn/open-apis/bot/v2/hook/x")).isEqualTo("feishu");
        verify(auditLogService).record(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void adminOpsServiceHandlesDlqRawPayloadDeleteBatchAndWorkerTriggers() throws Exception {
        MongoTemplate mongo = mock(MongoTemplate.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        when(redis.opsForStream()).thenReturn(streamOps);
        SlidingWindowRateLimiter rateLimiter = mock(SlidingWindowRateLimiter.class);
        OpsCommandPublisher publisher = new OpsCommandPublisher(redis, objectMapper);

        AdminOpsService opsService = new AdminOpsService(mongo, redis, publisher, rateLimiter, objectMapper);

        // 1) listDlq includes truncated raw_payload <= 4096 chars
        String hugePayload = "{\"origin_stream\":\"pulse:ops_commands\",\"error\":\"boom\",\"attempts\":3,\"pad\":\""
                + "x".repeat(5000) + "\"}";
        MapRecord<String, Object, Object> dlqRecord = StreamRecords.newRecord()
                .in(StreamTopics.DLQ)
                .withId(RecordId.of("1732548000-0"))
                .ofMap(Map.of("payload", hugePayload));
        when(streamOps.size(StreamTopics.DLQ)).thenReturn(1L);
        when(streamOps.reverseRange(eq(StreamTopics.DLQ), any(Range.class), any(Limit.class)))
                .thenReturn(List.of(dlqRecord));

        AdminDlqListPayload list = opsService.listDlq(10);
        assertThat(list.items()).hasSize(1);
        assertThat(list.items().get(0).rawPayload()).isNotNull();
        assertThat(list.items().get(0).rawPayload().length()).isLessThanOrEqualTo(4096);
        assertThat(list.items().get(0).rawPayload()).endsWith("...");

        // 2) deleteDlqEntry: 404 when missing, deletes when present
        when(streamOps.range(eq(StreamTopics.DLQ), eq(Range.closed("missing-0", "missing-0")))).thenReturn(List.of());
        assertThatThrownBy(() -> opsService.deleteDlqEntry("missing-0"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_FOUND);

        when(streamOps.range(eq(StreamTopics.DLQ), eq(Range.closed("1732548000-0", "1732548000-0"))))
                .thenReturn(List.of(dlqRecord));
        AdminDlqDeletePayload del = opsService.deleteDlqEntry("1732548000-0");
        assertThat(del.deleted()).isTrue();
        verify(streamOps).delete(StreamTopics.DLQ, "1732548000-0");

        // 3) batchReplayDlq replays valid entry and captures error on missing entry
        String replayablePayload = "{\"origin_stream\":\"pulse:ops_commands\",\"error\":\"tmp\",\"attempts\":2,"
                + "\"raw_envelope\":{\"event_id\":\"e1\",\"event_type\":\"crawl.trigger\",\"payload\":\"{}\"}}";
        MapRecord<String, Object, Object> replayRecord = StreamRecords.newRecord()
                .in(StreamTopics.DLQ)
                .withId(RecordId.of("1732548001-0"))
                .ofMap(Map.of("payload", replayablePayload));
        when(streamOps.range(eq(StreamTopics.DLQ), eq(Range.closed("1732548001-0", "1732548001-0"))))
                .thenReturn(List.of(replayRecord));
        when(streamOps.add(any(MapRecord.class), any(RedisStreamCommands.XAddOptions.class)))
                .thenReturn(RecordId.of("1732549000-0"));

        AdminDlqBatchReplayPayload batchReplay = opsService.batchReplayDlq(List.of("1732548001-0", "missing-0"));
        assertThat(batchReplay.requested()).isEqualTo(2);
        assertThat(batchReplay.succeeded()).isEqualTo(1);
        assertThat(batchReplay.failed()).isEqualTo(1);
        assertThat(batchReplay.errors()).hasSize(1);
        assertThat(batchReplay.errors().get(0).entryId()).isEqualTo("missing-0");

        // 4) batchDeleteDlq
        when(streamOps.delete(eq(StreamTopics.DLQ), any(String[].class))).thenReturn(2L);
        AdminDlqBatchDeletePayload batchDel = opsService.batchDeleteDlq(List.of("1732548001-0", "1732548002-0"));
        assertThat(batchDel.requested()).isEqualTo(2);
        assertThat(batchDel.deleted()).isEqualTo(2L);

        // 5) triggerTrendsRefresh & triggerHydrateShortArticles
        AdminOpsCommandPayload trendsCmd = opsService.triggerTrendsRefresh(14, "usr_admin");
        assertThat(trendsCmd.eventType()).isEqualTo(OpsCommandPublisher.EVENT_TRENDS_REFRESH);
        assertThat(trendsCmd.accepted()).isTrue();

        AdminOpsCommandPayload hydrateCmd = opsService.triggerHydrateShortArticles(40, "ithome", "usr_admin");
        assertThat(hydrateCmd.eventType()).isEqualTo(OpsCommandPublisher.EVENT_HYDRATE_SHORT_ARTICLES);
        assertThat(hydrateCmd.sourceId()).isEqualTo("ithome");

        ArgumentCaptor<MapRecord<String, String, String>> addCaptor = ArgumentCaptor.forClass(MapRecord.class);
        verify(streamOps, times(3)).add(addCaptor.capture(), any(RedisStreamCommands.XAddOptions.class));
        Map<String, String> hydrateFields = addCaptor.getAllValues().get(2).getValue();
        assertThat(hydrateFields.get("event_type")).isEqualTo("content.hydrate_short_articles");
        JsonNode hydratePayload = objectMapper.readTree(hydrateFields.get("payload"));
        assertThat(hydratePayload.get("limit").asInt()).isEqualTo(40);
        assertThat(hydratePayload.get("source_id").asText()).isEqualTo("ithome");
        assertThat(hydratePayload.get("operator_id").asText()).isEqualTo("usr_admin");

        // Out-of-range validation -> 40001
        assertThatThrownBy(() -> opsService.triggerTrendsRefresh(99, "usr_admin"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> opsService.triggerHydrateShortArticles(500, null, "usr_admin"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
        verify(redis, never()).keys(anyString());
    }
}
