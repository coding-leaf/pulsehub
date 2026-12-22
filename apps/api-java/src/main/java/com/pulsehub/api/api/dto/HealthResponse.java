package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/**
 * Health check response payload using snake_case JSON fields.
 */
public record HealthResponse(
        String service,
        String status,
        String version,
        String env,
        @JsonProperty("nosql_mode") String nosqlMode,
        @JsonProperty("dependencies") Map<String, String> dependencies
) {

    public HealthResponse(
            String service,
            String status,
            String version,
            String env,
            String nosqlMode
    ) {
        this(service, status, version, env, nosqlMode, Map.of("mongo", "UNKNOWN", "redis", "UNKNOWN"));
    }
}
