package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminSourcePatchRequest(
        @JsonProperty("enabled") Boolean enabled,
        @JsonProperty("name") @Size(min = 1, max = 80) String name,
        @JsonProperty("region") String region,
        @JsonProperty("connector_type") String connectorType,
        @JsonProperty("base_url") @Size(min = 1, max = 512) String baseUrl,
        @JsonProperty("use_proxy") Boolean useProxy,
        @JsonProperty("default_channel_key") @Size(min = 1, max = 64) String defaultChannelKey,
        @JsonProperty("max_items_per_run") @Min(1) @Max(50) Integer maxItemsPerRun
) {

    public AdminSourcePatchRequest(Boolean enabled) {
        this(enabled, null, null, null, null, null, null, null);
    }

    public boolean isToggleOnly() {
        return enabled != null
                && name == null
                && region == null
                && connectorType == null
                && baseUrl == null
                && useProxy == null
                && defaultChannelKey == null
                && maxItemsPerRun == null;
    }
}
