package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

/**
 * Response payload for {@code GET /api/v1/developer/api-keys}.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ApiKeyListResponse(
        @JsonProperty("active_key_count") int activeKeyCount,
        @JsonProperty("max_active_keys") int maxActiveKeys,
        @JsonProperty("effective_plan_tier") String effectivePlanTier,
        @JsonProperty("daily_quota_used") int dailyQuotaUsed,
        @JsonProperty("daily_quota_limit") int dailyQuotaLimit,
        @JsonProperty("available_scopes") List<String> availableScopes,
        @JsonProperty("items") List<ApiKeyItemDto> items
) {
}
