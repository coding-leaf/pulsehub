package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminRedemptionCodeItem(
        @JsonProperty("code_id") String codeId,
        @JsonProperty("batch_id") String batchId,
        @JsonProperty("code_masked") String codeMasked,
        @JsonProperty("target_plan_tier") String targetPlanTier,
        @JsonProperty("duration_days") int durationDays,
        @JsonProperty("seat_note") String seatNote,
        @JsonProperty("status") String status,
        @JsonProperty("expires_at") Instant expiresAt,
        @JsonProperty("redeemed_by_user_id") String redeemedByUserId,
        @JsonProperty("redeemed_by_email") String redeemedByEmail,
        @JsonProperty("redeemed_at") Instant redeemedAt,
        @JsonProperty("revoked_by") String revokedBy,
        @JsonProperty("revoked_at") Instant revokedAt,
        @JsonProperty("revoke_reason") String revokeReason,
        @JsonProperty("created_by") String createdBy,
        @JsonProperty("created_at") Instant createdAt
) {
}
