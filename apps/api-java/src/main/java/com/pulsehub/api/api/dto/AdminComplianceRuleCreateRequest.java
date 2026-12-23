package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AdminComplianceRuleCreateRequest(
        @NotBlank @Size(max = 120) String term,
        @NotBlank @JsonProperty("rule_type") String ruleType,
        @Size(max = 64) String category,
        Boolean enabled,
        @Size(max = 200) String note
) {
}
