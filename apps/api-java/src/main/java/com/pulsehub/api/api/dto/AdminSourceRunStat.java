package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminSourceRunStat(
        @JsonProperty("source_id") String sourceId,
        @JsonProperty("fetched") int fetched,
        @JsonProperty("inserted") int inserted,
        @JsonProperty("status") String status,
        @JsonProperty("error") String error,
        @JsonProperty("duration_ms") long durationMs
) {
}
