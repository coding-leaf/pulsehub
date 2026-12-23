package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RedemptionBatchResponse(
        @JsonProperty("batch_id") String batchId,
        @JsonProperty("target_plan_tier") String targetPlanTier,
        @JsonProperty("duration_days") int durationDays,
        @JsonProperty("count") int count,
        @JsonProperty("expires_at") Instant expiresAt,
        @JsonProperty("seat_note") String seatNote,
        @JsonProperty("reference_price_cny_each") double referencePriceCnyEach,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("codes") List<GeneratedRedemptionCodeItemDto> codes
) {
}
