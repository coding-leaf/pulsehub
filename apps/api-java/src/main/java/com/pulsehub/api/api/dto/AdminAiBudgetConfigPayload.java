package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminAiBudgetConfigPayload(
        @JsonProperty("daily_budget_usd") double dailyBudgetUsd,
        @JsonProperty("daily_token_limit") long dailyTokenLimit,
        @JsonProperty("prompt_usd_per_1m") double promptUsdPer1m,
        @JsonProperty("completion_usd_per_1m") double completionUsdPer1m,
        @JsonProperty("usd_to_cny_rate") double usdToCnyRate,
        @JsonProperty("emergency_stop") boolean emergencyStop,
        @JsonProperty("emergency_stop_reason") String emergencyStopReason,
        @JsonProperty("updated_by") String updatedBy,
        @JsonProperty("updated_at") Instant updatedAt
) {
}
