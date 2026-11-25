package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

/**
 * Channel or global zero-LLM trend overview payload aligned with contracts/openapi-skeleton.yaml (v0.4).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TrendOverviewResponse(
        @JsonProperty("channel_key") String channelKey,
        @JsonProperty("days") int days,
        @JsonProperty("series") List<TrendSeriesPointDto> series,
        @JsonProperty("hot_keywords") List<HotKeywordDto> hotKeywords,
        @JsonProperty("active_sources_count") long activeSourcesCount,
        @JsonProperty("total_passed_events") long totalPassedEvents,
        @JsonProperty("updated_at") Instant updatedAt
) {
}
