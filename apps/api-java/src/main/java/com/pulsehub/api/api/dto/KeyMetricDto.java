package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Key metric item with citation reference.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record KeyMetricDto(
        @JsonProperty("label") String label,
        @JsonProperty("value") String value,
        @JsonProperty("context") String context,
        @JsonProperty("cite_id") String citeId
) {
}
