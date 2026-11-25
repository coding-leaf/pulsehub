package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record QaAskResponse(
        @JsonProperty("qa_id") String qaId,
        @JsonProperty("scope_type") String scopeType,
        @JsonProperty("scope_id") String scopeId,
        @JsonProperty("question") String question,
        @JsonProperty("answer") String answer,
        @JsonProperty("key_points") List<QaKeyPointDto> keyPoints,
        @JsonProperty("citations") List<CitationDto> citations,
        @JsonProperty("insufficient_evidence") boolean insufficientEvidence,
        @JsonProperty("safety_status") String safetyStatus,
        @JsonProperty("created_at") Instant createdAt
) {
}
