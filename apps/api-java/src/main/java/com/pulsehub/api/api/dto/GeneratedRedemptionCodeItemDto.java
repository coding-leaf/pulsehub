package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record GeneratedRedemptionCodeItemDto(
        @JsonProperty("code_id") String codeId,
        @JsonProperty("code") String code,
        @JsonProperty("code_masked") String codeMasked
) {
}
