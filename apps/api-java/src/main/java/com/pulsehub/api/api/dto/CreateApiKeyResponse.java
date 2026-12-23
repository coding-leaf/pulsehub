package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * One-time creation response containing plaintext {@code api_key} and masked metadata.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CreateApiKeyResponse(
        @JsonProperty("api_key") String apiKey,
        @JsonProperty("item") ApiKeyItemDto item
) {
}
