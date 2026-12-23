package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record BillingPlanItemDto(
        @JsonProperty("plan_tier") String planTier,
        @JsonProperty("display_name") String displayName,
        @JsonProperty("monthly_price_cny") double monthlyPriceCny,
        @JsonProperty("radar_limit") int radarLimit,
        @JsonProperty("radar_matches_per_day") int radarMatchesPerDay,
        @JsonProperty("webhook_pushes_per_day") int webhookPushesPerDay,
        @JsonProperty("exports_per_day") int exportsPerDay,
        @JsonProperty("api_requests_per_day") int apiRequestsPerDay,
        @JsonProperty("ai_qa_per_day") int aiQaPerDay,
        @JsonProperty("radar_digests_per_day") int radarDigestsPerDay
) {
}
