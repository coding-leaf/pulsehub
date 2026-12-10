package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminAiDailyBillingItemDto(
        @JsonProperty("day") String day,
        @JsonProperty("call_count") long callCount,
        @JsonProperty("prompt_tokens") long promptTokens,
        @JsonProperty("completion_tokens") long completionTokens,
        @JsonProperty("total_tokens") long totalTokens,
        @JsonProperty("total_cost_usd") double totalCostUsd,
        @JsonProperty("total_cost_cny") double totalCostCny,
        @JsonProperty("budget_limit_usd") double budgetLimitUsd,
        @JsonProperty("token_limit") long tokenLimit,
        @JsonProperty("circuit_open") boolean circuitOpen,
        @JsonProperty("effective_blocked") boolean effectiveBlocked,
        @JsonProperty("blocked_count") long blockedCount,
        @JsonProperty("breakdown") List<AdminAiOperationBreakdownDto> breakdown
) {
}
