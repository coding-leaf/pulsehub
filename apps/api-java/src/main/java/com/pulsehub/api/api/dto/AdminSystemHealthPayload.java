package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public record AdminSystemHealthPayload(
        @JsonProperty("overall_status") String overallStatus,
        @JsonProperty("checked_at") Instant checkedAt,
        @JsonProperty("dependencies") Map<String, DependencyStatus> dependencies,
        @JsonProperty("workers") List<WorkerHeartbeatStatus> workers,
        @JsonProperty("streams") List<StreamBacklogStatus> streams,
        @JsonProperty("alerts") AlertStatus alerts
) {

    public record DependencyStatus(
            @JsonProperty("status") String status,
            @JsonProperty("latency_ms") Long latencyMs,
            @JsonProperty("detail") String detail
    ) {
    }

    public record WorkerHeartbeatStatus(
            @JsonProperty("role") String role,
            @JsonProperty("online") boolean online,
            @JsonProperty("consumer") String consumer,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("age_seconds") Long ageSeconds
    ) {
    }

    public record StreamBacklogStatus(
            @JsonProperty("stream") String stream,
            @JsonProperty("length") long length,
            @JsonProperty("pending") long pending
    ) {
    }

    public record AlertStatus(
            @JsonProperty("webhook_configured") boolean webhookConfigured,
            @JsonProperty("email_configured") boolean emailConfigured,
            @JsonProperty("cooldown_seconds") int cooldownSeconds,
            @JsonProperty("active_warnings") List<String> activeWarnings
    ) {
    }
}
