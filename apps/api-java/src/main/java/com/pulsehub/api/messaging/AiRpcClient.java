package com.pulsehub.api.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Synchronous Redis RPC client bridging {@code api-java} to the dedicated
 * Python AI worker consumer group ({@code pulse:ai_requests} / {@code cg-worker-ai}).
 */
@Service
public class AiRpcClient {

    public static final String EVENT_QA_ASK = "qa.ask";
    public static final String EVENT_RADAR_DIGEST = "radar.digest";
    private static final Duration DEFAULT_REPLY_TIMEOUT = Duration.ofSeconds(40);

    private final StringRedisTemplate redisTemplate;
    private final RedisStreamPublisher streamPublisher;
    private final ObjectMapper objectMapper;
    private final Duration replyTimeout;

    @Autowired
    public AiRpcClient(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            RedisStreamPublisher streamPublisher
    ) {
        this(redisTemplate, objectMapper, streamPublisher, DEFAULT_REPLY_TIMEOUT);
    }

    public AiRpcClient(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this(redisTemplate, objectMapper, new RedisStreamPublisher(redisTemplate), DEFAULT_REPLY_TIMEOUT);
    }

    public AiRpcClient(StringRedisTemplate redisTemplate, ObjectMapper objectMapper, Duration replyTimeout) {
        this(redisTemplate, objectMapper, new RedisStreamPublisher(redisTemplate), replyTimeout);
    }

    public AiRpcClient(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            RedisStreamPublisher streamPublisher,
            Duration replyTimeout
    ) {
        this.redisTemplate = redisTemplate;
        this.streamPublisher = streamPublisher;
        this.objectMapper = objectMapper;
        this.replyTimeout = replyTimeout != null ? replyTimeout : DEFAULT_REPLY_TIMEOUT;
    }

    public QaAskResponse requestQaAsk(QaAskRpcRequest request) {
        String requestId = newRequestId();
        String replyKey = StreamTopics.RPC_REPLY_PREFIX + requestId;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("request_id", requestId);
        payload.put("reply_key", replyKey);
        payload.put("user_id", request.userId());
        payload.put("scope_type", request.scopeType());
        payload.put("scope_id", request.scopeId());
        payload.put("question", request.question());
        payload.put("channel_key", request.channelKey());
        payload.put("radar_event_ids", request.radarEventIds() != null ? request.radarEventIds() : List.of());

        return executeRpc(EVENT_QA_ASK, request.traceId(), replyKey, payload, QaAskResponse.class);
    }

    public RadarDigestResponse requestRadarDigest(RadarDigestRpcRequest request) {
        String requestId = newRequestId();
        String replyKey = StreamTopics.RPC_REPLY_PREFIX + requestId;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("request_id", requestId);
        payload.put("reply_key", replyKey);
        payload.put("user_id", request.userId());
        payload.put("radar_id", request.radarId());
        payload.put("radar_name", request.radarName());
        payload.put("semantic_query", request.semanticQuery());
        payload.put("event_ids", request.eventIds() != null ? request.eventIds() : List.of());
        payload.put("force", request.force());

        return executeRpc(EVENT_RADAR_DIGEST, request.traceId(), replyKey, payload, RadarDigestResponse.class);
    }

    private <T> T executeRpc(
            String eventType,
            String traceId,
            String replyKey,
            Map<String, Object> payload,
            Class<T> responseType
    ) {
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new PulseHubException(ErrorCode.INTERNAL_ERROR, "failed to serialize ai request payload", ex);
        }

        StreamEnvelope envelope = StreamEnvelope.aiRequest(eventType, traceId, payloadJson);
        String rawReply;
        try {
            streamPublisher.publish(StreamTopics.AI_REQUESTS, envelope);
            rawReply = redisTemplate.opsForList().leftPop(replyKey, replyTimeout);
        } catch (QueryTimeoutException ex) {
            throw new PulseHubException(ErrorCode.AI_TIMEOUT, ErrorCode.AI_TIMEOUT.getDefaultMessage(), ex);
        } catch (DataAccessException ex) {
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "AI 消息总线暂时不可用，请稍后重试", ex);
        }

        if (rawReply == null || rawReply.isBlank()) {
            throw new PulseHubException(ErrorCode.AI_TIMEOUT, "AI 分析耗时较长，请稍后重试");
        }

        return parseReply(rawReply, responseType);
    }

    private <T> T parseReply(String rawReply, Class<T> responseType) {
        JsonNode root;
        try {
            root = objectMapper.readTree(rawReply);
        } catch (JsonProcessingException ex) {
            throw new PulseHubException(ErrorCode.AI_RPC_ERROR, "AI 服务返回格式异常", ex);
        }

        if (!root.path("ok").asBoolean(false)) {
            String errorCode = root.path("error_code").asText("");
            String message = root.path("message").asText("");
            if ("SAFETY_REFUSED".equals(errorCode)) {
                throw new PulseHubException(
                        ErrorCode.SAFETY_BLOCKED,
                        nonBlankOrDefault(message, "内容涉及受限信息，已拒绝处理")
                );
            }
            if ("AI_BUDGET_EXCEEDED".equals(errorCode)) {
                throw new PulseHubException(
                        ErrorCode.AI_BUDGET_EXCEEDED,
                        nonBlankOrDefault(message, "今日 AI 分析预算已达上限，请明日再试")
                );
            }
            if ("NO_PASSED_EVENTS".equals(errorCode)) {
                throw new PulseHubException(
                        ErrorCode.NO_PASSED_EVENTS,
                        nonBlankOrDefault(message, "暂未找到足够的相关报道")
                );
            }
            throw new PulseHubException(
                    ErrorCode.AI_RPC_ERROR,
                    nonBlankOrDefault(message, "AI 服务暂时不可用，请稍后重试")
            );
        }

        JsonNode dataNode = root.get("data");
        if (dataNode == null || dataNode.isNull()) {
            throw new PulseHubException(ErrorCode.AI_RPC_ERROR, "AI 服务返回结果为空");
        }
        try {
            return objectMapper.treeToValue(dataNode, responseType);
        } catch (JsonProcessingException ex) {
            throw new PulseHubException(ErrorCode.AI_RPC_ERROR, "AI 响应数据结构解析失败", ex);
        }
    }

    private static String newRequestId() {
        return "air_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static String nonBlankOrDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    public record QaAskRpcRequest(
            String userId,
            String scopeType,
            String scopeId,
            String question,
            String channelKey,
            List<String> radarEventIds,
            String traceId
    ) {
    }

    public record RadarDigestRpcRequest(
            String userId,
            String radarId,
            String radarName,
            String semanticQuery,
            List<String> eventIds,
            boolean force,
            String traceId
    ) {
    }
}
