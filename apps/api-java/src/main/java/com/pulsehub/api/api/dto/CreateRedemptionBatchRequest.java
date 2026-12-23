package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CreateRedemptionBatchRequest(
        @Min(1) @Max(50) @JsonProperty("count") int count,
        @JsonProperty("target_plan_tier") String targetPlanTier,
        @Min(1) @Max(3650) @JsonProperty("duration_days") int durationDays,
        @Min(1) @Max(3650) @JsonProperty("expires_in_days") Integer expiresInDays,
        @Size(max = 120) @JsonProperty("seat_note") String seatNote
) {
}
