package com.pulsehub.api.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

public record AdminTrendsRefreshRequest(
        @Min(1) @Max(30) Integer days
) {
}
