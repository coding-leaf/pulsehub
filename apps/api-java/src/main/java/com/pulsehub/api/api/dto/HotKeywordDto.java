package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Zero-LLM burst keyword item aligned with contracts/openapi-skeleton.yaml (v0.4).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record HotKeywordDto(
        @JsonProperty("keyword") String keyword,
        @JsonProperty("count") int count,
        @JsonProperty("burst_ratio") double burstRatio,
        @JsonProperty("channel_key") String channelKey,
        @JsonProperty("sample_event_id") String sampleEventId
) {
}
