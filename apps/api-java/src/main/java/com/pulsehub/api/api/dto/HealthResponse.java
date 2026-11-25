package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Health check response payload using snake_case JSON fields.
 */
public record HealthResponse(
        String service,
        String status,
        String version,
        String env,
        @JsonProperty("nosql_mode") String nosqlMode
) {
}
