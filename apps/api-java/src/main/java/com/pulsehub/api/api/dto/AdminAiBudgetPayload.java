package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminAiBudgetPayload(
        @JsonProperty("day") String day,
        @JsonProperty("circuit_open") boolean circuitOpen,
        @JsonProperty("total_cost_usd") double totalCostUsd,
        @JsonProperty("budget_limit_usd") double budgetLimitUsd
) {
}
