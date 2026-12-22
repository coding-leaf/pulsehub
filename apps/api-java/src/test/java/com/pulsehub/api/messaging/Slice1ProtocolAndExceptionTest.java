package com.pulsehub.api.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.common.TraceContext;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.notification.WebhookUrlValidator;
import com.pulsehub.api.security.TurnstileVerifier;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;

class Slice1ProtocolAndExceptionTest {

    @AfterEach
    void clearTrace() {
        TraceContext.clear();
    }

    @Test
    void streamEnvelopeUnifiesV10AndAcceptsLegacyVersionsAndPropagatesTraceId() {
        TraceContext.set("tr_req_1234567890ab");
        try {
            assertThat(ApiResponse.ok("ok").traceId()).isEqualTo("tr_req_1234567890ab");
            assertThat(StreamEnvelope.summaryRequested(null, "{}").schemaVersion()).isEqualTo("1.0");
            assertThat(StreamEnvelope.radarSync("radar.upserted", null, "{}").schemaVersion()).isEqualTo("1.0");
            assertThat(StreamEnvelope.aiRequest("qa.ask", null, "{}").schemaVersion()).isEqualTo("1.0");
            assertThat(StreamEnvelope.opsCommand("crawl.trigger", null, "{}").schemaVersion()).isEqualTo("1.0");
            StreamEnvelope dlq = StreamEnvelope.dlqEntry(null, "{}");
            assertThat(dlq.schemaVersion()).isEqualTo("1.0");
            assertThat(dlq.traceId()).isEqualTo("tr_req_1234567890ab");
            assertThat(dlq.eventId()).matches("^evt_msg_[0-9a-f]{16}$");

            Map<String, String> fields = dlq.toFieldMap();
            StreamEnvelope roundtripped = StreamEnvelope.fromFieldMap(Map.copyOf(fields));
            assertThat(roundtripped.eventId()).isEqualTo(dlq.eventId());
            assertThat(roundtripped.schemaVersion()).isEqualTo("1.0");
        } finally {
            TraceContext.clear();
        }

        for (String v : List.of("0.2", "0.3", "0.5", "1.0")) {
            StreamEnvelope parsed = StreamEnvelope.fromFieldMap(Map.of(
                    "event_id", "evt_msg_0000000000000001",
                    "event_type", "summary.completed",
                    "schema_version", v,
                    "occurred_at", Instant.now().toString(),
                    "trace_id", "tr_0000000000000001",
                    "producer", "worker-py",
                    "payload", "{}"
            ));
            assertThat(parsed.schemaVersion()).isEqualTo(v);
        }

        assertThatThrownBy(() -> StreamEnvelope.fromFieldMap(Map.of(
                "event_id", "evt_msg_bad",
                "event_type", "summary.completed",
                "schema_version", "9.9",
                "occurred_at", Instant.now().toString(),
                "trace_id", "tr_bad",
                "producer", "worker-py",
                "payload", "{}"
        ))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unsupported stream schema_version");
    }

    @Test
    void dlqPublisherPropagatesSerializationAndRedisFailures() throws Exception {
        ObjectMapper brokenMapper = mock(ObjectMapper.class);
        when(brokenMapper.writeValueAsString(any()))
                .thenThrow(new JsonProcessingException("boom") {});
        RedisStreamPublisher publisher = mock(RedisStreamPublisher.class);
        DlqPublisher dlq = new DlqPublisher(publisher, brokenMapper);

        assertThatThrownBy(() -> dlq.publishDeadLetter("s", "1-0", "err", 3, Map.of("k", "v")))
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(JsonProcessingException.class);
        verify(publisher, never()).publish(any(), any());

        RedisStreamPublisher failingPublisher = mock(RedisStreamPublisher.class);
        when(failingPublisher.publish(any(), any()))
                .thenThrow(new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "down"));
        DlqPublisher dlqRedisFail = new DlqPublisher(failingPublisher, new ObjectMapper());
        assertThatThrownBy(() -> dlqRedisFail.publishDeadLetter("s", "1-0", "err", 3, Map.of("k", "v")))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.DEPENDENCY_UNAVAILABLE);
    }

    @Test
    @SuppressWarnings("unchecked")
    void summaryCompletedStreamPollerRoutesToDlqAfter3FailuresAndSkipsAckWhenDlqThrows() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        SummaryCompletedHandler handler = mock(SummaryCompletedHandler.class);
        DlqPublisher dlqPublisher = mock(DlqPublisher.class);
        when(redisTemplate.opsForStream()).thenReturn(streamOps);
        when(streamOps.createGroup(eq(StreamTopics.SUMMARY_COMPLETED), any(ReadOffset.class), eq(StreamTopics.CG_API_EVENTS)))
                .thenReturn("OK");
        when(streamOps.pending(eq(StreamTopics.SUMMARY_COMPLETED), eq(StreamTopics.CG_API_EVENTS), any(Range.class), eq(20L)))
                .thenReturn(new PendingMessages(StreamTopics.CG_API_EVENTS, List.of()));

        MapRecord<String, Object, Object> rec = StreamRecords.newRecord()
                .in(StreamTopics.SUMMARY_COMPLETED)
                .withId(RecordId.of("200-0"))
                .ofMap(Map.of(
                        "event_id", "evt_msg_sum_fail",
                        "event_type", "summary.completed",
                        "schema_version", "1.0",
                        "occurred_at", "2026-12-22T10:00:00Z",
                        "trace_id", "tr_sum_fail",
                        "producer", "worker-py",
                        "payload", "{\"channel_key\":\"ai_tech\"}"
                ));
        when(streamOps.read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class)))
                .thenReturn(List.of(rec));
        doThrow(new RedisConnectionFailureException("cache down")).when(handler).handleEnvelope(any());
        doThrow(new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "dlq down"))
                .doNothing()
                .when(dlqPublisher).publishDeadLetter(any(), any(), any(), anyInt(), any());

        SummaryCompletedStreamPoller poller = new SummaryCompletedStreamPoller(redisTemplate, handler, dlqPublisher);
        poller.pollSummaryCompleted();
        poller.pollSummaryCompleted();
        // 3rd attempt: DLQ throws -> must NOT acknowledge
        poller.pollSummaryCompleted();
        verify(streamOps, never()).acknowledge(StreamTopics.SUMMARY_COMPLETED, StreamTopics.CG_API_EVENTS, RecordId.of("200-0"));

        // 4th attempt: DLQ succeeds -> acknowledges once
        poller.pollSummaryCompleted();
        verify(dlqPublisher, times(2)).publishDeadLetter(
                eq(StreamTopics.SUMMARY_COMPLETED), eq("200-0"), eq("cache down"), anyInt(), any());
        verify(streamOps, times(1)).acknowledge(
                StreamTopics.SUMMARY_COMPLETED, StreamTopics.CG_API_EVENTS, RecordId.of("200-0"));
    }

    @Test
    void webhookValidatorBlocksIpv4MappedIpv6AndDetectsOfficialHosts() {
        PulseHubProperties customAllowedProps = new PulseHubProperties(
                "1.0",
                "dev",
                "3-mode",
                "http://localhost:8080",
                "http://localhost:5173",
                List.of("http://localhost:5173"),
                null,
                null,
                new PulseHubProperties.WebhookProperties(true),
                null,
                null,
                null
        );
        WebhookUrlValidator validator = new WebhookUrlValidator(customAllowedProps);

        assertThatThrownBy(() -> validator.validate("feishu", "https://[::ffff:127.0.0.1]/hook"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> validator.validate("feishu", "https://[::ffff:169.254.169.254]/latest"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThat(WebhookUrlValidator.detectOfficialChannelType("https://open.feishu.cn/open-apis/bot/v2/hook/x"))
                .isEqualTo("feishu");
        assertThat(WebhookUrlValidator.detectOfficialChannelType("https://oapi.dingtalk.com/robot/send?access_token=x"))
                .isEqualTo("dingtalk");
        assertThat(WebhookUrlValidator.detectOfficialChannelType("https://qyapi.weixin.qq.com/cgi-bin/webhook/send"))
                .isEqualTo("wecom");
        assertThat(WebhookUrlValidator.detectOfficialChannelType("https://example.com/hook")).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void turnstileVerifierMaps5xxTimeoutAndIoErrorsToDependencyUnavailable() throws Exception {
        PulseHubProperties props = new PulseHubProperties(
                "1.0",
                "prod",
                "3-mode",
                "https://api.example.com",
                "https://web.example.com",
                List.of("https://web.example.com"),
                null,
                null,
                null,
                null,
                new PulseHubProperties.AuthProperties(600, 60, 5, false, "site", "secret"),
                null
        );
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> status503 = mock(HttpResponse.class);
        when(status503.statusCode()).thenReturn(503);
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(status503)
                .thenThrow(new HttpTimeoutException("timeout"))
                .thenThrow(new IOException("conn reset"))
                .thenThrow(new InterruptedException("interrupted"));

        TurnstileVerifier verifier = new TurnstileVerifier(props, new ObjectMapper(), client, URI.create("https://example.com/verify"));

        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> verifier.verify("tok", "1.2.3.4"))
                    .isInstanceOf(PulseHubException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.DEPENDENCY_UNAVAILABLE);
        }
        // Clear interrupted flag set by the 4th case
        assertThat(Thread.interrupted()).isTrue();
    }

    @Test
    void globalExceptionHandlerReturnsJsonAndProperHttpStatuses() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<ApiResponse<Void>> unreadable = handler.handleUnreadableBody(
                mock(HttpMessageNotReadableException.class));
        assertThat(unreadable.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(unreadable.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);

        ResponseEntity<ApiResponse<Void>> missing = handler.handleMissingParam(
                new MissingServletRequestParameterException("q", "String"));
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missing.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);

        ResponseEntity<ApiResponse<Void>> method = handler.handleMethodNotSupported(
                new HttpRequestMethodNotSupportedException("DELETE"));
        assertThat(method.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(method.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);

        ResponseEntity<ApiResponse<Void>> media = handler.handleMediaTypeNotSupported(
                new HttpMediaTypeNotSupportedException("text/plain"));
        assertThat(media.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(media.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);

        ResponseEntity<ApiResponse<Void>> notAccept = handler.handleMediaTypeNotAcceptable(
                new HttpMediaTypeNotAcceptableException("text/markdown"));
        assertThat(notAccept.getStatusCode()).isEqualTo(HttpStatus.NOT_ACCEPTABLE);
        assertThat(notAccept.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);

        ResponseEntity<ApiResponse<Void>> serverErr = handler.handlePulseHubException(
                new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "down", new RuntimeException("root")));
        assertThat(serverErr.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(serverErr.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
    }

    @Test
    void notificationInboxMarksFailedCleanlyWhenSecretBoxDecryptThrows() {
        var mongo = mock(org.springframework.data.mongodb.core.MongoTemplate.class);
        var dlvRepo = mock(com.pulsehub.api.repository.DeliveryLogRepository.class);
        var evtRepo = mock(com.pulsehub.api.repository.EventRepository.class);
        var chRepo = mock(com.pulsehub.api.repository.NotificationChannelRepository.class);
        var secretBox = mock(com.pulsehub.api.security.SecretBox.class);
        var mailSender = mock(com.pulsehub.api.notification.MailSender.class);
        var webhookClient = mock(com.pulsehub.api.notification.WebhookClient.class);
        var rateLimiter = mock(com.pulsehub.api.ratelimit.SlidingWindowRateLimiter.class);
        var props = new PulseHubProperties("1.0", "dev", "3-mode", "http://localhost:8080", "http://localhost:5173",
                List.of("http://localhost:5173"), null, null, null, null, null, null);

        var failedBefore = new com.pulsehub.api.domain.DeliveryLogDocument(
                "id1", "dlv_1", "rm:1", "usr_1", "rad_1", "雷达", "evt_1", "标题", "摘要",
                "ai_tech", "feishu", "nch_1", 0.9, List.of("核电"), "failed", null, 1, "old err", null, Instant.now(), "1.0");
        var claimed = new com.pulsehub.api.domain.DeliveryLogDocument(
                "id1", "dlv_1", "rm:1", "usr_1", "rad_1", "雷达", "evt_1", "标题", "摘要",
                "ai_tech", "feishu", "nch_1", 0.9, List.of("核电"), "retrying", null, 2, "old err", null, Instant.now(), "1.0");
        var failedAfter = new com.pulsehub.api.domain.DeliveryLogDocument(
                "id1", "dlv_1", "rm:1", "usr_1", "rad_1", "雷达", "evt_1", "标题", "摘要",
                "ai_tech", "feishu", "nch_1", 0.9, List.of("核电"), "failed", null, 2, "通知渠道凭据解密失败，请重新配置", null, Instant.now(), "1.0");
        var passedEvent = new com.pulsehub.api.domain.EventDocument(
                "e1", "evt_1", "evt_1", "ai_tech", "标题", "摘要", null, List.of(), List.of(), List.of(), List.of(),
                List.of("源"), 1, 1, "passed", true, 80.0, Instant.now(), Instant.now(), "1.0");
        var channel = new com.pulsehub.api.domain.NotificationChannelDocument(
                "c1", "nch_1", "usr_1", "usr_1", "feishu", "飞书", "***", "bad-cipher", true, true, Instant.now(), Instant.now(), "1.0");

        when(dlvRepo.findByDeliveryIdAndUserId("dlv_1", "usr_1")).thenReturn(java.util.Optional.of(failedBefore));
        when(mongo.findAndModify(any(), any(), any(), eq(com.pulsehub.api.domain.DeliveryLogDocument.class)))
                .thenReturn(claimed)
                .thenReturn(failedAfter);
        when(evtRepo.findByEventIdAndSafetyStatus("evt_1", "passed")).thenReturn(java.util.Optional.of(passedEvent));
        when(chRepo.findByChannelConfigIdAndUserId("nch_1", "usr_1")).thenReturn(java.util.Optional.of(channel));
        when(secretBox.decrypt("bad-cipher")).thenThrow(new IllegalStateException("decrypt failed"));

        var service = new com.pulsehub.api.notification.NotificationInboxService(
                mongo, dlvRepo, evtRepo, chRepo, secretBox, mailSender, webhookClient, rateLimiter, props);
        var resp = service.retryFailedDelivery("usr_1", "dlv_1");

        assertThat(resp.status()).isEqualTo("failed");
        assertThat(resp.errorMessage()).contains("解密失败");
        verify(mongo, times(2)).findAndModify(any(), any(), any(), eq(com.pulsehub.api.domain.DeliveryLogDocument.class));
        verify(webhookClient, never()).sendText(any());
    }
}
