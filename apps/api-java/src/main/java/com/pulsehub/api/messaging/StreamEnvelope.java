package com.pulsehub.api.messaging;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.UUID;

/**
 * Cross-language Redis Streams entry envelope aligned with contracts/redis-streams.md (v0.2).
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

    public static final String SCHEMA_VERSION = "0.2";
    public static final String PRODUCER_API_JAVA = "api-java";

    public static StreamEnvelope summaryRequested(String traceId, String payloadJson) {
        String effectiveTraceId = (traceId == null || traceId.isBlank())
                ? "tr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                : traceId;
        String eventId = "evt_msg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        return new StreamEnvelope(
                eventId,
                "summary.requested",
                SCHEMA_VERSION,
                Instant.now(),
                effectiveTraceId,
                PRODUCER_API_JAVA,
                payloadJson
        );
    }
}
