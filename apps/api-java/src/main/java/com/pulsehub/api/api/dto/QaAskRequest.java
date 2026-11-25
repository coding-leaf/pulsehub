package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record QaAskRequest(
        @NotBlank @Size(min = 2, max = 300) @JsonProperty("question") String question,
        @NotBlank @JsonProperty("scope_type") String scopeType,
        @JsonProperty("scope_id") String scopeId
) {
}
