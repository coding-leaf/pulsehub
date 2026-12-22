package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

public record AdminUserItem(
        @JsonProperty("user_id") String userId,
        @JsonProperty("email") String email,
        @JsonProperty("display_name") String displayName,
        @JsonProperty("role") String role,
        @JsonProperty("plan_tier") String planTier,
        @JsonProperty("status") String status,
        @JsonProperty("email_verified") boolean emailVerified,
        @JsonProperty("token_version") long tokenVersion,
        @JsonProperty("radar_count") long radarCount,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("updated_at") Instant updatedAt
) {
}
