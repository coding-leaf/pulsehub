package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record QaCompareResponse(
        String status,
        @JsonProperty("safety_status") String safetyStatus,
        String title,
        @JsonProperty("executive_summary") String executiveSummary,
        @JsonProperty("common_threads") List<String> commonThreads,
        @JsonProperty("key_differences") List<KeyDifference> keyDifferences,
        @JsonProperty("event_matrix") List<EventMatrixRow> eventMatrix,
        List<CitationDto> citations,
        String model
) {

    public record KeyDifference(
            String dimension,
            String summary,
            @JsonProperty("cite_ids") List<String> citeIds
    ) {
    }

    public record EventMatrixRow(
            @JsonProperty("event_id") String eventId,
            String title,
            @JsonProperty("channel_key") String channelKey,
            @JsonProperty("heat_score") double heatScore,
            @JsonProperty("core_takeaway") String coreTakeaway
    ) {
    }
}
