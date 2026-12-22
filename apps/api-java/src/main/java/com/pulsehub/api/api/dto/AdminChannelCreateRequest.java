package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record AdminChannelCreateRequest(
        @JsonProperty("channel_key")
        @NotBlank
        @Pattern(regexp = "^[a-z][a-z0-9_]{1,31}$", message = "channel_key must match ^[a-z][a-z0-9_]{1,31}$")
        String channelKey,
        @JsonProperty("display_name") @NotBlank @Size(min = 1, max = 40) String displayName,
        @JsonProperty("description") @Size(max = 200) String description,
        @JsonProperty("sort_order") @NotNull @Min(0) @Max(999) Integer sortOrder,
        @JsonProperty("enabled") @NotNull Boolean enabled,
        @JsonProperty("compliance_policy") AdminChannelItem.CompliancePolicyDto compliancePolicy
) {
}
