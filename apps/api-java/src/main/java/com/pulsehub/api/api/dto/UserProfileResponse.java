package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record UserProfileResponse(
        @JsonProperty("user_id") String userId,
        @JsonProperty("email") String email,
        @JsonProperty("display_name") String displayName,
        @JsonProperty("role") String role,
        @JsonProperty("plan_tier") String planTier,
        @JsonProperty("preferred_channels") List<String> preferredChannels,
        @JsonProperty("email_verified") boolean emailVerified,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("plan_expires_at") Instant planExpiresAt
) {

    public UserProfileResponse(
            String userId,
            String email,
            String displayName,
            String role,
            String planTier,
            List<String> preferredChannels,
            boolean emailVerified,
            Instant createdAt
    ) {
        this(userId, email, displayName, role, planTier, preferredChannels, emailVerified, createdAt, null);
    }

    public UserProfileResponse(
            String userId,
            String email,
            String displayName,
            String role,
            String planTier,
            List<String> preferredChannels,
            Instant createdAt
    ) {
        this(userId, email, displayName, role, planTier, preferredChannels, true, createdAt, null);
    }
}
