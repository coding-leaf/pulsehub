package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CurrentPlanInfoDto(
        @JsonProperty("plan_tier") String planTier,
        @JsonProperty("plan_expires_at") Instant planExpiresAt,
        @JsonProperty("is_permanent") boolean isPermanent
) {
}
