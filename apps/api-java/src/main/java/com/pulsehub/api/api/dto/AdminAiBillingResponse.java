package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminAiBillingResponse(
        @JsonProperty("config") AdminAiBudgetConfigPayload config,
        @JsonProperty("today") AdminAiDailyBillingItemDto today,
        @JsonProperty("period_days") int periodDays,
        @JsonProperty("period_summary") AdminAiBillingPeriodSummaryDto periodSummary,
        @JsonProperty("daily") List<AdminAiDailyBillingItemDto> daily,
        @JsonProperty("unit_economics") AdminAiUnitEconomicsDto unitEconomics
) {
    public AdminAiBillingResponse(
            AdminAiBudgetConfigPayload config,
            AdminAiDailyBillingItemDto today,
            int periodDays,
            AdminAiBillingPeriodSummaryDto periodSummary,
            List<AdminAiDailyBillingItemDto> daily
    ) {
        this(config, today, periodDays, periodSummary, daily, null);
    }
}
