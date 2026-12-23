package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

/**
 * Masked API key summary DTO returned to the key owner (never exposes plaintext or hash).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ApiKeyItemDto(
        @JsonProperty("key_id") String keyId,
        @JsonProperty("name") String name,
        @JsonProperty("key_prefix") String keyPrefix,
        @JsonProperty("key_masked") String keyMasked,
        @JsonProperty("scopes") List<String> scopes,
        @JsonProperty("status") String status,
        @JsonProperty("expires_at") Instant expiresAt,
        @JsonProperty("last_used_at") Instant lastUsedAt,
        @JsonProperty("request_count") long requestCount,
        @JsonProperty("revoked_at") Instant revokedAt,
        @JsonProperty("created_at") Instant createdAt
) {
}
