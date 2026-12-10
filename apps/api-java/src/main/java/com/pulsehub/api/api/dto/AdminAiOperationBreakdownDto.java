package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminAiOperationBreakdownDto(
        @JsonProperty("operation") String operation,
        @JsonProperty("label") String label,
        @JsonProperty("calls") long calls,
        @JsonProperty("prompt_tokens") long promptTokens,
        @JsonProperty("completion_tokens") long completionTokens,
        @JsonProperty("total_tokens") long totalTokens,
        @JsonProperty("cost_usd") double costUsd,
        @JsonProperty("cost_cny") double costCny,
        @JsonProperty("share_pct") double sharePct
) {
}
