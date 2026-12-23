package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Request body for {@code POST /api/v1/developer/api-keys}.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CreateApiKeyRequest(
        @JsonProperty("name")
        @NotBlank(message = "name is required")
        @Size(max = 64, message = "name must not exceed 64 characters")
        String name,
        @JsonProperty("scopes")
        @NotEmpty(message = "at least one scope is required")
        List<String> scopes,
        @JsonProperty("expires_in_days")
        @Min(value = 1, message = "expires_in_days must be between 1 and 3650")
        @Max(value = 3650, message = "expires_in_days must be between 1 and 3650")
        Integer expiresInDays
) {
}
