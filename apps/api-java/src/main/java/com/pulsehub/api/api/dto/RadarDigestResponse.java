package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RadarDigestResponse(
        @JsonProperty("digest_id") String digestId,
        @JsonProperty("summary") String summary,
        @JsonProperty("key_changes") List<RadarDigestKeyChangeDto> keyChanges,
        @JsonProperty("citations") List<CitationDto> citations,
        @JsonProperty("covered_event_count") int coveredEventCount,
        @JsonProperty("source_event_ids") List<String> sourceEventIds,
        @JsonProperty("cached") boolean cached,
        @JsonProperty("generated_at") Instant generatedAt
) {
}
