package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record AdminSourceCreateRequest(
        @JsonProperty("source_id")
        @NotBlank
        @Pattern(regexp = "^[a-z][a-z0-9_-]{1,47}$", message = "source_id must match ^[a-z][a-z0-9_-]{1,47}$")
        String sourceId,
        @JsonProperty("name") @NotBlank @Size(min = 1, max = 80) String name,
        @JsonProperty("region") @NotBlank String region,
        @JsonProperty("connector_type") @NotBlank String connectorType,
        @JsonProperty("base_url") @NotBlank @Size(min = 1, max = 512) String baseUrl,
        @JsonProperty("use_proxy") @NotNull Boolean useProxy,
        @JsonProperty("default_channel_key") @NotBlank @Size(min = 1, max = 64) String defaultChannelKey,
        @JsonProperty("max_items_per_run") @NotNull @Min(1) @Max(50) Integer maxItemsPerRun,
        @JsonProperty("enabled") @NotNull Boolean enabled
) {
}
