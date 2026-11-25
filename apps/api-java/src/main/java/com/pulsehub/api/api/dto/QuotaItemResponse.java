package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record QuotaItemResponse(
        @JsonProperty("metric") String metric,
        @JsonProperty("used") int used,
        @JsonProperty("limit") int limit,
        @JsonProperty("day") String day
) {
}
