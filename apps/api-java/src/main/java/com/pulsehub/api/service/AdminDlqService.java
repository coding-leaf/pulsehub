package com.pulsehub.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.AdminDlqBatchDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqBatchReplayPayload;
import com.pulsehub.api.api.dto.AdminDlqDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqItem;
import com.pulsehub.api.api.dto.AdminDlqListPayload;
import com.pulsehub.api.api.dto.AdminDlqReplayPayload;
import com.pulsehub.api.common.BsonDocumentUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.security.AuthenticatedUser;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Dead-letter queue inspection, whitelisted replay, deletion, and batch management
 * extracted from {@link AdminOpsService}.
 */
@Service
public class AdminDlqService {

    private static final Logger log = LoggerFactory.getLogger(AdminDlqService.class);
    private static final int MAX_DLQ_LIMIT = 50;
    private static final int MAX_DLQ_BATCH_SIZE = 50;
    private static final int MAX_DLQ_RAW_PAYLOAD_LENGTH = 4096;

    private static final Set<String> REPLAY_ALLOWED_STREAMS = Set.of(
            StreamTopics.SUMMARY_REQUESTS,
            StreamTopics.RADAR_SYNC,
            StreamTopics.RADAR_MATCHES,
            StreamTopics.OPS_COMMANDS
    );

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final AdminAuditLogService auditLogService;

    @Autowired
    public AdminDlqService(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            AdminAuditLogService auditLogService
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.auditLogService = auditLogService;
    }

    public AdminDlqService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this(redisTemplate, objectMapper, null);
    }

    public AdminDlqListPayload listDlq(int limit) {
        if (limit < 1 || limit > MAX_DLQ_LIMIT) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "limit must be between 1 and " + MAX_DLQ_LIMIT);
        }
        long totalCount = OpsSignalEvaluator.readDlqLength(redisTemplate);
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream()
                .reverseRange(StreamTopics.DLQ, Range.unbounded(), Limit.limit().count(limit));
        if (records == null || records.isEmpty()) {
            return new AdminDlqListPayload(totalCount, List.of());
        }
        List<AdminDlqItem> items = records.stream().map(this::toDlqItem).toList();
        return new AdminDlqListPayload(totalCount, items);
    }

    public AdminDlqReplayPayload replayDlqEntry(String entryId) {
        return replayDlqEntry(entryId, null, null);
    }

    public AdminDlqReplayPayload replayDlqEntry(String entryId, AuthenticatedUser actor, String actorIp) {
        String normalizedEntryId = requireNonBlank(entryId, "entry_id");
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream()
                .range(StreamTopics.DLQ, Range.closed(normalizedEntryId, normalizedEntryId));
        if (records == null || records.isEmpty()) {
            throw new PulseHubException(ErrorCode.NOT_FOUND, "dlq entry not found: " + normalizedEntryId);
        }

        MapRecord<String, Object, Object> record = records.get(0);
        Map<Object, Object> raw = record.getValue();
        JsonNode payloadNode = parseJsonNode(BsonDocumentUtils.asString(raw != null ? raw.get("payload") : null, null));

        String originStream = extractString(payloadNode, "origin_stream", raw, "origin_stream");
        if (originStream == null || !REPLAY_ALLOWED_STREAMS.contains(originStream)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "origin_stream is not allowed for replay: " + originStream
            );
        }

        Map<String, String> replayedFields = extractRawEnvelopeFields(payloadNode, raw);
        if (replayedFields.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "dlq entry missing raw_envelope");
        }

        MapRecord<String, String, String> replayRecord = StreamRecords
                .newRecord()
                .in(originStream)
                .ofMap(replayedFields);

        RecordId replayedId = redisTemplate.opsForStream().add(
                replayRecord,
                RedisStreamCommands.XAddOptions.maxlen(StreamTopics.MAX_STREAM_LEN).approximateTrimming(true)
        );
        redisTemplate.opsForStream().delete(StreamTopics.DLQ, normalizedEntryId);

        AdminDlqReplayPayload result = new AdminDlqReplayPayload(
                normalizedEntryId,
                originStream,
                replayedId != null ? replayedId.getValue() : null,
                true
        );
        if (auditLogService != null && actor != null) {
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("origin_stream", result.originStream());
            after.put("replayed_entry_id", result.replayedEntryId());
            after.put("replayed", result.replayed());
            auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                    actor, actorIp, "dlq.replay", "dlq", normalizedEntryId, null, null, after
            ));
        }
        return result;
    }

    public AdminDlqDeletePayload deleteDlqEntry(String entryId) {
        return deleteDlqEntry(entryId, null, null);
    }

    public AdminDlqDeletePayload deleteDlqEntry(String entryId, AuthenticatedUser actor, String actorIp) {
        String normalizedEntryId = requireNonBlank(entryId, "entry_id");
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream()
                .range(StreamTopics.DLQ, Range.closed(normalizedEntryId, normalizedEntryId));
        if (records == null || records.isEmpty()) {
            throw new PulseHubException(ErrorCode.NOT_FOUND, "dlq entry not found: " + normalizedEntryId);
        }
        redisTemplate.opsForStream().delete(StreamTopics.DLQ, normalizedEntryId);
        AdminDlqDeletePayload result = new AdminDlqDeletePayload(normalizedEntryId, true);
        if (auditLogService != null && actor != null) {
            auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                    actor, actorIp, "dlq.delete", "dlq", normalizedEntryId, null, null, Map.of("deleted", true)
            ));
        }
        return result;
    }

    public AdminDlqBatchReplayPayload batchReplayDlq(List<String> rawEntryIds) {
        return batchReplayDlq(rawEntryIds, null, null);
    }

    public AdminDlqBatchReplayPayload batchReplayDlq(List<String> rawEntryIds, AuthenticatedUser actor, String actorIp) {
        List<String> entryIds = normalizeBatchEntryIds(rawEntryIds);
        int succeeded = 0;
        List<AdminDlqBatchReplayPayload.EntryError> errors = new ArrayList<>();
        for (String id : entryIds) {
            try {
                replayDlqEntry(id);
                succeeded++;
            } catch (Exception ex) {
                errors.add(new AdminDlqBatchReplayPayload.EntryError(
                        id,
                        ex.getMessage() != null ? ex.getMessage() : "replay failed"
                ));
            }
        }
        AdminDlqBatchReplayPayload result = new AdminDlqBatchReplayPayload(entryIds.size(), succeeded, errors.size(), errors);
        if (auditLogService != null && actor != null) {
            auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                    actor, actorIp, "dlq.batch_replay", "dlq", "batch:" + result.requested(), null, null,
                    Map.of("requested", result.requested(), "succeeded", result.succeeded(), "failed", result.failed())
            ));
        }
        return result;
    }

    public AdminDlqBatchDeletePayload batchDeleteDlq(List<String> rawEntryIds) {
        return batchDeleteDlq(rawEntryIds, null, null);
    }

    public AdminDlqBatchDeletePayload batchDeleteDlq(List<String> rawEntryIds, AuthenticatedUser actor, String actorIp) {
        List<String> entryIds = normalizeBatchEntryIds(rawEntryIds);
        Long deleted = redisTemplate.opsForStream().delete(StreamTopics.DLQ, entryIds.toArray(new String[0]));
        long deletedCount = deleted != null ? Math.max(0L, deleted) : 0L;
        AdminDlqBatchDeletePayload result = new AdminDlqBatchDeletePayload(entryIds.size(), deletedCount);
        if (auditLogService != null && actor != null) {
            auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                    actor, actorIp, "dlq.batch_delete", "dlq", "batch:" + result.requested(), null, null,
                    Map.of("requested", result.requested(), "deleted", result.deleted())
            ));
        }
        return result;
    }

    private AdminDlqItem toDlqItem(MapRecord<String, Object, Object> record) {
        String entryId = record.getId().getValue();
        Map<Object, Object> raw = record.getValue();
        String rawPayloadStr = BsonDocumentUtils.asString(raw != null ? raw.get("payload") : null, null);
        JsonNode payloadNode = parseJsonNode(rawPayloadStr);

        String originStream = extractString(payloadNode, "origin_stream", raw, "origin_stream");
        String originEntryId = extractString(payloadNode, "origin_entry_id", raw, "origin_entry_id");
        String error = extractString(payloadNode, "error", raw, "error");
        int attempts = extractInt(payloadNode, "attempts", raw, "attempts", 1);
        String occurredAt = extractString(payloadNode, "occurred_at", raw, "occurred_at");
        String traceId = extractString(payloadNode, "trace_id", raw, "trace_id");
        String truncatedRawPayload = buildTruncatedRawPayload(rawPayloadStr, raw);

        return new AdminDlqItem(
                entryId,
                originStream != null ? originStream : "",
                originEntryId,
                error != null ? error : "unknown error",
                attempts,
                occurredAt,
                traceId,
                truncatedRawPayload
        );
    }

    private String buildTruncatedRawPayload(String payloadStr, Map<Object, Object> raw) {
        String candidate = payloadStr;
        if ((candidate == null || candidate.isBlank()) && raw != null && !raw.isEmpty()) {
            try {
                Map<String, Object> copy = new LinkedHashMap<>();
                raw.forEach((k, v) -> {
                    if (k != null) {
                        copy.put(k.toString(), v != null ? v.toString() : null);
                    }
                });
                candidate = objectMapper.writeValueAsString(copy);
            } catch (Exception ex) {
                candidate = raw.toString();
            }
        }
        if (candidate == null || candidate.isBlank()) {
            return null;
        }
        return candidate.length() <= MAX_DLQ_RAW_PAYLOAD_LENGTH
                ? candidate
                : candidate.substring(0, MAX_DLQ_RAW_PAYLOAD_LENGTH - 3) + "...";
    }

    private Map<String, String> extractRawEnvelopeFields(JsonNode payloadNode, Map<Object, Object> raw) {
        Map<String, String> fields = new LinkedHashMap<>();
        if (payloadNode != null && payloadNode.has("raw_envelope") && payloadNode.get("raw_envelope").isObject()) {
            JsonNode envelopeNode = payloadNode.get("raw_envelope");
            Iterator<Map.Entry<String, JsonNode>> iterator = envelopeNode.fields();
            while (iterator.hasNext()) {
                Map.Entry<String, JsonNode> entry = iterator.next();
                JsonNode val = entry.getValue();
                if (val == null || val.isNull()) {
                    continue;
                }
                if (val.isTextual() || val.isValueNode()) {
                    fields.put(entry.getKey(), val.asText());
                } else {
                    try {
                        fields.put(entry.getKey(), objectMapper.writeValueAsString(val));
                    } catch (JsonProcessingException ex) {
                        throw new PulseHubException(
                                ErrorCode.INTERNAL_ERROR, "failed to serialize raw_envelope field", ex);
                    }
                }
            }
            return fields;
        }
        Object rawObj = raw != null ? raw.get("raw_envelope") : null;
        if (rawObj instanceof Map<?, ?> rawMap) {
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    fields.put(entry.getKey().toString(), entry.getValue().toString());
                }
            }
        }
        return fields;
    }

    private JsonNode parseJsonNode(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            log.debug("Failed to parse DLQ payload JSON: {}", ex.getMessage());
            return null;
        }
    }

    private static List<String> normalizeBatchEntryIds(List<String> rawEntryIds) {
        if (rawEntryIds == null || rawEntryIds.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "entry_ids must not be empty");
        }
        List<String> normalized = rawEntryIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if (normalized.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "entry_ids must contain at least one valid id");
        }
        if (normalized.size() > MAX_DLQ_BATCH_SIZE) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "entry_ids must contain at most " + MAX_DLQ_BATCH_SIZE + " entries"
            );
        }
        return normalized;
    }

    private static String extractString(JsonNode node, String nodeKey, Map<Object, Object> raw, String rawKey) {
        if (node != null && node.hasNonNull(nodeKey)) {
            String value = node.get(nodeKey).asText();
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        if (raw != null && raw.get(rawKey) != null) {
            String value = raw.get(rawKey).toString();
            if (!value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static int extractInt(JsonNode node, String nodeKey, Map<Object, Object> raw, String rawKey, int fallback) {
        if (node != null && node.hasNonNull(nodeKey) && node.get(nodeKey).isNumber()) {
            return node.get(nodeKey).asInt();
        }
        if (raw != null && raw.get(rawKey) != null) {
            if (raw.get(rawKey) instanceof Number num) {
                return num.intValue();
            }
            try {
                return Integer.parseInt(raw.get(rawKey).toString());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, fieldName + " must not be blank");
        }
        return value.trim();
    }
}
