package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminAiUnitEconomicsDto(
        @JsonProperty("period_days") int periodDays,
        @JsonProperty("pro_monthly_price_cny") double proMonthlyPriceCny,
        @JsonProperty("active_pro_users") long activeProUsers,
        @JsonProperty("total_reference_revenue_cny") double totalReferenceRevenueCny,
        @JsonProperty("total_ai_cost_cny") double totalAiCostCny,
        @JsonProperty("net_margin_cny") double netMarginCny,
        @JsonProperty("cost_basis") String costBasis,
        @JsonProperty("operation_unit_costs") List<OperationUnitCostDto> operationUnitCosts,
        @JsonProperty("pro_stress_test") ProStressTestDto proStressTest
) {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record OperationUnitCostDto(
            @JsonProperty("operation") String operation,
            @JsonProperty("label") String label,
            @JsonProperty("calls") long calls,
            @JsonProperty("avg_tokens_per_call") long avgTokensPerCall,
            @JsonProperty("avg_cost_usd_per_call") double avgCostUsdPerCall,
            @JsonProperty("avg_cost_cny_per_call") double avgCostCnyPerCall
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ProStressTestDto(
            @JsonProperty("pro_monthly_price_cny") double proMonthlyPriceCny,
            @JsonProperty("daily_ai_qa_limit") int dailyAiQaLimit,
            @JsonProperty("daily_radar_digest_limit") int dailyRadarDigestLimit,
            @JsonProperty("qa_unit_cost_cny") double qaUnitCostCny,
            @JsonProperty("digest_unit_cost_cny") double digestUnitCostCny,
            @JsonProperty("report_unit_cost_cny") double reportUnitCostCny,
            @JsonProperty("typical_monthly_cost_cny") double typicalMonthlyCostCny,
            @JsonProperty("typical_gross_margin_pct") double typicalGrossMarginPct,
            @JsonProperty("full_load_monthly_cost_cny") double fullLoadMonthlyCostCny,
            @JsonProperty("full_load_gross_margin_pct") double fullLoadGrossMarginPct
    ) {
    }
}
