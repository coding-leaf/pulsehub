package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Size;

public record AdminUserPatchRequest(
        String status,
        String role,
        @JsonProperty("plan_tier") String planTier,
        @Size(max = 200) String reason
) {
}
