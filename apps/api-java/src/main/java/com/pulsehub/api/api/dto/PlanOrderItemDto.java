package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record PlanOrderItemDto(
        @JsonProperty("order_id") String orderId,
        @JsonProperty("user_id") String userId,
        @JsonProperty("user_email") String userEmail,
        @JsonProperty("source") String source,
        @JsonProperty("code_id") String codeId,
        @JsonProperty("batch_id") String batchId,
        @JsonProperty("code_masked") String codeMasked,
        @JsonProperty("from_plan_tier") String fromPlanTier,
        @JsonProperty("to_plan_tier") String toPlanTier,
        @JsonProperty("duration_days") int durationDays,
        @JsonProperty("effective_from") Instant effectiveFrom,
        @JsonProperty("effective_until") Instant effectiveUntil,
        @JsonProperty("reference_price_cny") double referencePriceCny,
        @JsonProperty("status") String status,
        @JsonProperty("created_at") Instant createdAt
) {
}
