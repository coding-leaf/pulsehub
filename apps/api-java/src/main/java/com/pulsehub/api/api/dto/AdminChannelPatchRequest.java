package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

public record AdminChannelPatchRequest(
        @JsonProperty("display_name") @Size(min = 1, max = 40) String displayName,
        @JsonProperty("description") @Size(max = 200) String description,
        @JsonProperty("sort_order") @Min(0) @Max(999) Integer sortOrder,
        @JsonProperty("enabled") Boolean enabled,
        @JsonProperty("compliance_policy") AdminChannelItem.CompliancePolicyDto compliancePolicy
) {
}
