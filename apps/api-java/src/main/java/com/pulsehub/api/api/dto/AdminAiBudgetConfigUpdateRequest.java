package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.NotNull;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminAiBudgetConfigUpdateRequest(
        @NotNull @JsonProperty("daily_budget_usd") Double dailyBudgetUsd,
        @NotNull @JsonProperty("daily_token_limit") Long dailyTokenLimit,
        @NotNull @JsonProperty("prompt_usd_per_1m") Double promptUsdPer1m,
        @NotNull @JsonProperty("completion_usd_per_1m") Double completionUsdPer1m,
        @NotNull @JsonProperty("usd_to_cny_rate") Double usdToCnyRate
) {
}
