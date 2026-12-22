package com.pulsehub.api.messaging;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.pulsehub.api.common.TraceContext;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Cross-language Redis Streams entry envelope aligned with contracts/redis-streams.md (v1.0).
 * Producers always emit {@code schema_version = "1.0"}; consumers accept {@code 0.2, 0.3, 0.5, 1.0}.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record StreamEnvelope(
        @JsonProperty("event_id") String eventId,
        @JsonProperty("event_type") String eventType,
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("occurred_at") Instant occurredAt,
        @JsonProperty("trace_id") String traceId,
        @JsonProperty("producer") String producer,
        @JsonProperty("payload") String payload
) {

    public static final String SCHEMA_VERSION = "1.0";
    public static final Set<String> SUPPORTED_SCHEMA_VERSIONS = Set.of("0.2", "0.3", "0.5", "1.0");
    public static final String PRODUCER_API_JAVA = "api-java";

    public static StreamEnvelope summaryRequested(String traceId, String payloadJson) {
        return create("summary.requested", SCHEMA_VERSION, traceId, payloadJson);
    }

    public static StreamEnvelope radarSync(String eventType, String traceId, String payloadJson) {
        return create(eventType, SCHEMA_VERSION, traceId, payloadJson);
    }

    public static StreamEnvelope aiRequest(String eventType, String traceId, String payloadJson) {
        return create(eventType, SCHEMA_VERSION, traceId, payloadJson);
    }

    public static StreamEnvelope opsCommand(String eventType, String traceId, String payloadJson) {
        return create(eventType, SCHEMA_VERSION, traceId, payloadJson);
    }

    public static StreamEnvelope dlqEntry(String traceId, String payloadJson) {
        return create("dlq.dead_letter", SCHEMA_VERSION, traceId, payloadJson);
    }

    public Map<String, String> toFieldMap() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("event_id", eventId);
        fields.put("event_type", eventType);
        fields.put("schema_version", schemaVersion);
        fields.put("occurred_at", (occurredAt != null ? occurredAt : Instant.now()).toString());
        fields.put("trace_id", TraceContext.resolve(traceId));
        fields.put("producer", producer);
        fields.put("payload", payload != null ? payload : "{}");
        return fields;
    }

    public static StreamEnvelope fromFieldMap(Map<Object, Object> values) {
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("stream record values must not be empty");
        }
        String schemaVersion = stringVal(values.get("schema_version"));
        if (!SUPPORTED_SCHEMA_VERSIONS.contains(schemaVersion)) {
            throw new IllegalArgumentException("unsupported stream schema_version: " + schemaVersion);
        }
        String occurredAtRaw = stringVal(values.get("occurred_at"));
        Instant occurredAt = occurredAtRaw.isBlank() ? Instant.now() : Instant.parse(occurredAtRaw);
        return new StreamEnvelope(
                stringVal(values.get("event_id")),
                stringVal(values.get("event_type")),
                schemaVersion,
                occurredAt,
                stringVal(values.get("trace_id")),
                stringVal(values.get("producer")),
                stringVal(values.get("payload"))
        );
    }

    private static StreamEnvelope create(String eventType, String schemaVersion, String traceId, String payloadJson) {
        String effectiveTraceId = TraceContext.resolve(traceId);
        String eventId = "evt_msg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        return new StreamEnvelope(
                eventId,
                eventType,
                schemaVersion,
                Instant.now(),
                effectiveTraceId,
                PRODUCER_API_JAVA,
                payloadJson
        );
    }

    private static String stringVal(Object value) {
        return value == null ? "" : value.toString();
    }
}
