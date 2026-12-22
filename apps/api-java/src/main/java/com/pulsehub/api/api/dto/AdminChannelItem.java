package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

public record AdminChannelItem(
        @JsonProperty("channel_key") String channelKey,
        @JsonProperty("display_name") String displayName,
        @JsonProperty("description") String description,
        @JsonProperty("sort_order") int sortOrder,
        @JsonProperty("enabled") boolean enabled,
        @JsonProperty("compliance_policy") CompliancePolicyDto compliancePolicy,
        @JsonProperty("updated_at") Instant updatedAt
) {

    public record CompliancePolicyDto(
            @JsonProperty("forbid_investment_advice") boolean forbidInvestmentAdvice,
            @JsonProperty("forbid_stock_recommendation") boolean forbidStockRecommendation
    ) {
    }
}
