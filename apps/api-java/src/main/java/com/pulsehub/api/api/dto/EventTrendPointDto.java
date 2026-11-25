package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;

/**
 * Single event heat time-series data point aligned with contracts/openapi-skeleton.yaml (v0.4).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EventTrendPointDto(
        @JsonProperty("ts") Instant ts,
        @JsonProperty("heat_score") double heatScore,
        @JsonProperty("article_velocity") int articleVelocity,
        @JsonProperty("source_diversity") int sourceDiversity
) {
}
