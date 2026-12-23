package com.pulsehub.api.api.dto;

import jakarta.validation.constraints.Size;

public record AdminComplianceRulePatchRequest(
        Boolean enabled,
        @Size(max = 64) String category,
        @Size(max = 200) String note
) {
}
