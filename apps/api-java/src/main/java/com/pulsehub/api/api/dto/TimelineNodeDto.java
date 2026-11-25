package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;

/**
 * Traceable chronological timeline entry.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TimelineNodeDto(
        @JsonProperty("ts") Instant ts,
        @JsonProperty("node_type") String nodeType,
        @JsonProperty("fact") String fact,
        @JsonProperty("cite_id") String citeId
) {
}
