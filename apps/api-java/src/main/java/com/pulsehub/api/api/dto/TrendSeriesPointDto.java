package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Daily heat and volume bucket point for trend overview charts.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TrendSeriesPointDto(
        @JsonProperty("bucket") String bucket,
        @JsonProperty("event_count") int eventCount,
        @JsonProperty("article_count") int articleCount,
        @JsonProperty("avg_heat") double avgHeat,
        @JsonProperty("max_heat") double maxHeat
) {
}
