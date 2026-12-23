package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

public record AdminComplianceSummaryResponse(
        String version,
        @JsonProperty("builtin_tier1_count") int builtinTier1Count,
        @JsonProperty("builtin_category_counts") Map<String, Integer> builtinCategoryCounts,
        @JsonProperty("builtin_leader_count") int builtinLeaderCount,
        @JsonProperty("builtin_finance_rule_count") int builtinFinanceRuleCount,
        @JsonProperty("dynamic_counts") DynamicCounts dynamicCounts
) {

    public record DynamicCounts(
            long block,
            @JsonProperty("allow_context") long allowContext,
            @JsonProperty("finance_advice") long financeAdvice,
            long total
    ) {
    }
}
