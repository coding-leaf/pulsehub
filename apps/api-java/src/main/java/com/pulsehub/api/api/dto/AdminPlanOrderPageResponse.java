package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminPlanOrderPageResponse(
        @JsonProperty("items") List<PlanOrderItemDto> items,
        @JsonProperty("page") int page,
        @JsonProperty("size") int size,
        @JsonProperty("total") long total,
        @JsonProperty("summary") AdminPlanOrderSummary summary
) {
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AdminPlanOrderSummary(
            @JsonProperty("total_orders") long totalOrders,
            @JsonProperty("redemption_orders") long redemptionOrders,
            @JsonProperty("admin_grant_orders") long adminGrantOrders,
            @JsonProperty("total_reference_revenue_cny") double totalReferenceRevenueCny,
            @JsonProperty("active_pro_users") long activeProUsers
    ) {
    }
}
