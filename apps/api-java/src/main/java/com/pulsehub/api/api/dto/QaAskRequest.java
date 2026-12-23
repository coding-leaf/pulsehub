package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

public record QaAskRequest(
        @NotBlank @Size(min = 2, max = 300) @JsonProperty("question") String question,
        @NotBlank @JsonProperty("scope_type") String scopeType,
        @JsonProperty("scope_id") String scopeId,
        @Size(max = 5) @JsonProperty("history") List<QaTurn> history
) {

    public QaAskRequest(String question, String scopeType, String scopeId) {
        this(question, scopeType, scopeId, null);
    }

    public record QaTurn(
            @JsonProperty("question") String question,
            @JsonProperty("answer") String answer
    ) {
    }
}
