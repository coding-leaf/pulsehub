package com.pulsehub.api.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Publishes admin operations commands ({@code crawl.trigger}, {@code source.reset_circuit},
 * {@code trends.refresh}) as {@link StreamEnvelope} entries to {@code pulse:ops_commands}.
 */
@Service
public class OpsCommandPublisher {

    public static final String EVENT_CRAWL_TRIGGER = "crawl.trigger";
    public static final String EVENT_SOURCE_RESET_CIRCUIT = "source.reset_circuit";
    public static final String EVENT_TRENDS_REFRESH = "trends.refresh";
    public static final String EVENT_CONTENT_BLOCK_SYNC = "content.block_sync";
    public static final String EVENT_HYDRATE_SHORT_ARTICLES = "content.hydrate_short_articles";

    private final RedisStreamPublisher streamPublisher;
    private final ObjectMapper objectMapper;

    @Autowired
    public OpsCommandPublisher(RedisStreamPublisher streamPublisher, ObjectMapper objectMapper) {
        this.streamPublisher = streamPublisher;
        this.objectMapper = objectMapper;
    }

    public OpsCommandPublisher(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this(new RedisStreamPublisher(redisTemplate), objectMapper);
    }

    public PublishedOpsCommand publishCrawlTrigger(String sourceId, String operatorId, String traceId) {
        String normalizedSource = normalizeBlankToNull(sourceId);
        String commandId = newCommandId();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command_id", commandId);
        payload.put("source_id", normalizedSource);
        payload.put("operator_id", normalizeBlankToNull(operatorId));

        RecordId recordId = publish(EVENT_CRAWL_TRIGGER, traceId, payload);
        return new PublishedOpsCommand(commandId, EVENT_CRAWL_TRIGGER, normalizedSource, recordId);
    }

    public PublishedOpsCommand publishResetCircuit(String sourceId, String operatorId, String traceId) {
        String normalizedSource = normalizeBlankToNull(sourceId);
        String commandId = newCommandId();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command_id", commandId);
        payload.put("source_id", normalizedSource);
        payload.put("operator_id", normalizeBlankToNull(operatorId));

        RecordId recordId = publish(EVENT_SOURCE_RESET_CIRCUIT, traceId, payload);
        return new PublishedOpsCommand(commandId, EVENT_SOURCE_RESET_CIRCUIT, normalizedSource, recordId);
    }

    public PublishedOpsCommand publishTrendsRefresh(int days, String operatorId, String traceId) {
        String commandId = newCommandId();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command_id", commandId);
        payload.put("days", days);
        payload.put("operator_id", normalizeBlankToNull(operatorId));

        RecordId recordId = publish(EVENT_TRENDS_REFRESH, traceId, payload);
        return new PublishedOpsCommand(commandId, EVENT_TRENDS_REFRESH, null, recordId);
    }

    public PublishedOpsCommand publishContentBlockSync(
            String clusterId,
            String reason,
            String operatorId,
            String traceId
    ) {
        String normalizedClusterId = normalizeBlankToNull(clusterId);
        if (normalizedClusterId == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "cluster_id is required");
        }
        String normalizedReason = normalizeBlankToNull(reason);
        if (normalizedReason == null) {
            normalizedReason = "manual_block";
        }
        String commandId = newCommandId();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command_id", commandId);
        payload.put("cluster_id", normalizedClusterId);
        payload.put("reason", normalizedReason);
        payload.put("operator_id", normalizeBlankToNull(operatorId));

        RecordId recordId = publish(EVENT_CONTENT_BLOCK_SYNC, traceId, payload);
        return new PublishedOpsCommand(commandId, EVENT_CONTENT_BLOCK_SYNC, normalizedClusterId, recordId);
    }

    public PublishedOpsCommand publishHydrateShortArticles(
            int limit,
            String sourceId,
            String operatorId,
            String traceId
    ) {
        int clampedLimit = Math.max(1, Math.min(200, limit));
        String normalizedSource = normalizeBlankToNull(sourceId);
        String commandId = newCommandId();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command_id", commandId);
        payload.put("limit", clampedLimit);
        payload.put("source_id", normalizedSource);
        payload.put("operator_id", normalizeBlankToNull(operatorId));

        RecordId recordId = publish(EVENT_HYDRATE_SHORT_ARTICLES, traceId, payload);
        return new PublishedOpsCommand(commandId, EVENT_HYDRATE_SHORT_ARTICLES, normalizedSource, recordId);
    }

    private RecordId publish(String eventType, String traceId, Map<String, Object> payload) {
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new PulseHubException(ErrorCode.INTERNAL_ERROR, "failed to serialize ops command payload", ex);
        }

        StreamEnvelope envelope = StreamEnvelope.opsCommand(eventType, traceId, payloadJson);
        return streamPublisher.publish(StreamTopics.OPS_COMMANDS, envelope);
    }

    private static String newCommandId() {
        return "cmd_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static String normalizeBlankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    public record PublishedOpsCommand(
            String commandId,
            String eventType,
            String sourceId,
            RecordId recordId
    ) {
    }
}
