package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;

public record RadarDigestArchiveResponse(
        List<RadarDigestArchiveItem> items,
        long total
) {

    public record RadarDigestArchiveItem(
            @JsonProperty("digest_id") String digestId,
            @JsonProperty("radar_id") String radarId,
            String summary,
            @JsonProperty("key_changes") List<RadarDigestKeyChangeDto> keyChanges,
            List<CitationDto> citations,
            @JsonProperty("covered_event_count") int coveredEventCount,
            @JsonProperty("source_event_ids") List<String> sourceEventIds,
            String model,
            @JsonProperty("created_at") Instant createdAt
    ) {
    }
}
