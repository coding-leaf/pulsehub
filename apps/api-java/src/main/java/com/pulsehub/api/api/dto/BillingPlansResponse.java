package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record BillingPlansResponse(
        @JsonProperty("current_plan") CurrentPlanInfoDto currentPlan,
        @JsonProperty("plans") List<BillingPlanItemDto> plans,
        @JsonProperty("orders") List<PlanOrderItemDto> orders
) {
}
