package com.pulsehub.api.api.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record AdminComplianceTestRequest(
        @NotNull @Size(max = 10000) String text
) {
}
