package com.pulsehub.api.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class AiRpcClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    @SuppressWarnings("unchecked")
    void requestQaAskPublishesV05EnvelopeAndParsesSuccessReply() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        ListOperations<String, String> listOps = mock(ListOperations.class);
        when(redisTemplate.opsForStream()).thenReturn(streamOps);
        when(redisTemplate.opsForList()).thenReturn(listOps);
        when(streamOps.add(any(MapRecord.class), any(RedisStreamCommands.XAddOptions.class)))
                .thenReturn(RecordId.of("1-0"));

        String okJson = """
                {
                  "ok": true,
                  "data": {
                    "qa_id": "qa_001",
                    "scope_type": "event",
                    "scope_id": "evt_1",
                    "question": "核心时间节点是什么？",
                    "answer": "项目于 2026 年启动 [A1-S1]。",
                    "key_points": [{"text": "2026年启动", "cite_id": "A1-S1"}],
                    "citations": [
                      {"cite_id": "A1-S1", "article_id": "art_1", "url": "https://www.qstheory.cn/1/c.html", "source_name": "求是网", "title": "报道", "verbatim_quote": "2026年启动", "event_id": "evt_1"},
                      {"cite_id": "A2-S1", "article_id": "art_2", "url": "https://www.qstheory.cn/2/c.html", "source_name": "新华社", "title": "报道2", "verbatim_quote": "进展顺利", "cluster_id": "evt_2"}
                    ],
                    "insufficient_evidence": false,
                    "safety_status": "passed",
                    "created_at": "2026-11-26T00:30:05Z"
                  }
                }
                """;
        when(listOps.leftPop(anyString(), eq(Duration.ofSeconds(40)))).thenReturn(okJson);

        AiRpcClient client = new AiRpcClient(redisTemplate, objectMapper);
        QaAskResponse result = client.requestQaAsk(new AiRpcClient.QaAskRpcRequest(
                "usr_1", "event", "evt_1", "核心时间节点是什么？", null, List.of(), "tr_1"
        ));

        assertThat(result.qaId()).isEqualTo("qa_001");
        assertThat(result.citations()).hasSize(2);
        assertThat(result.citations().get(0).eventId()).isEqualTo("evt_1");
        assertThat(result.citations().get(1).eventId()).isEqualTo("evt_2");
        assertThat(result.insufficientEvidence()).isFalse();

        ArgumentCaptor<MapRecord<String, String, String>> recordCaptor = ArgumentCaptor.forClass(MapRecord.class);
        verify(streamOps).add(recordCaptor.capture(), any(RedisStreamCommands.XAddOptions.class));
        MapRecord<String, String, String> sent = recordCaptor.getValue();
        assertThat(sent.getStream()).isEqualTo(StreamTopics.AI_REQUESTS);
        assertThat(sent.getValue().get("schema_version")).isEqualTo("1.0");
        assertThat(sent.getValue().get("producer")).isEqualTo("api-java");
        assertThat(sent.getValue().get("event_type")).isEqualTo("qa.ask");

        JsonNode payloadNode = objectMapper.readTree(sent.getValue().get("payload"));
        assertThat(payloadNode.get("reply_key").asText()).startsWith(StreamTopics.RPC_REPLY_PREFIX);
        assertThat(payloadNode.get("request_id").asText()).startsWith("air_");
    }

    @Test
    @SuppressWarnings("unchecked")
    void mapsTimeoutBudgetNoEventsAndGenericErrorsCorrectly() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        ListOperations<String, String> listOps = mock(ListOperations.class);
        when(redisTemplate.opsForStream()).thenReturn(streamOps);
        when(redisTemplate.opsForList()).thenReturn(listOps);
        when(streamOps.add(any(MapRecord.class), any(RedisStreamCommands.XAddOptions.class)))
                .thenReturn(RecordId.of("1-0"));

        AiRpcClient client = new AiRpcClient(redisTemplate, objectMapper);
        var digestReq = new AiRpcClient.RadarDigestRpcRequest(
                "usr_1", "rad_1", "雷达", "核电", List.of("evt_1"), false, null
        );

        // 1. Timeout (null reply) -> 504 / 50401
        when(listOps.leftPop(anyString(), eq(Duration.ofSeconds(40)))).thenReturn(null);
        assertThatThrownBy(() -> client.requestRadarDigest(digestReq))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> {
                    PulseHubException pex = (PulseHubException) ex;
                    assertThat(pex.getErrorCode()).isEqualTo(ErrorCode.AI_TIMEOUT);
                    assertThat(pex.getErrorCode().getCode()).isEqualTo(50401);
                    assertThat(pex.getMessage()).isEqualTo("AI 分析耗时较长，请稍后重试");
                });

        // 2. AI_BUDGET_EXCEEDED -> 503 / 50302
        when(listOps.leftPop(anyString(), eq(Duration.ofSeconds(40))))
                .thenReturn("""
                        {"ok":false,"error_code":"AI_BUDGET_EXCEEDED","message":"今日预算已耗尽"}
                        """);
        assertThatThrownBy(() -> client.requestRadarDigest(digestReq))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> {
                    PulseHubException pex = (PulseHubException) ex;
                    assertThat(pex.getErrorCode()).isEqualTo(ErrorCode.AI_BUDGET_EXCEEDED);
                    assertThat(pex.getErrorCode().getCode()).isEqualTo(50302);
                });

        // 3. NO_PASSED_EVENTS -> 400 / 40005
        when(listOps.leftPop(anyString(), eq(Duration.ofSeconds(40))))
                .thenReturn("""
                        {"ok":false,"error_code":"NO_PASSED_EVENTS","message":"无已过审事件"}
                        """);
        assertThatThrownBy(() -> client.requestRadarDigest(digestReq))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> {
                    PulseHubException pex = (PulseHubException) ex;
                    assertThat(pex.getErrorCode()).isEqualTo(ErrorCode.NO_PASSED_EVENTS);
                    assertThat(pex.getErrorCode().getCode()).isEqualTo(40005);
                });

        // 4. SAFETY_REFUSED -> 403 / 40303
        when(listOps.leftPop(anyString(), eq(Duration.ofSeconds(40))))
                .thenReturn("""
                        {"ok":false,"error_code":"SAFETY_REFUSED","message":"内容涉及受限信息"}
                        """);
        assertThatThrownBy(() -> client.requestRadarDigest(digestReq))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> {
                    PulseHubException pex = (PulseHubException) ex;
                    assertThat(pex.getErrorCode()).isEqualTo(ErrorCode.SAFETY_BLOCKED);
                    assertThat(pex.getErrorCode().getCode()).isEqualTo(40303);
                });

        // 5. Generic error -> 502 / 50201
        when(listOps.leftPop(anyString(), eq(Duration.ofSeconds(40))))
                .thenReturn("""
                        {"ok":false,"error_code":"INTERNAL_ERROR","message":"upstream error"}
                        """);
        assertThatThrownBy(() -> client.requestRadarDigest(digestReq))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> {
                    PulseHubException pex = (PulseHubException) ex;
                    assertThat(pex.getErrorCode()).isEqualTo(ErrorCode.AI_RPC_ERROR);
                    assertThat(pex.getErrorCode().getCode()).isEqualTo(50201);
                });

        // 5. Success digest reply
        when(listOps.leftPop(anyString(), eq(Duration.ofSeconds(40))))
                .thenReturn("""
                        {
                          "ok": true,
                          "data": {
                            "digest_id": "dig_01",
                            "summary": "阶段汇总",
                            "key_changes": [{"fact": "推进一期建设", "event_id": "evt_1", "cite_id": "A1-S1"}],
                            "citations": [],
                            "covered_event_count": 1,
                            "source_event_ids": ["evt_1"],
                            "cached": false,
                            "generated_at": "2026-11-26T00:35:00Z"
                          }
                        }
                        """);
        RadarDigestResponse digest = client.requestRadarDigest(digestReq);
        assertThat(digest.digestId()).isEqualTo("dig_01");
        assertThat(digest.sourceEventIds()).containsExactly("evt_1");
    }
}
