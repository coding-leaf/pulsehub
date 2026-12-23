package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;

public record SourceDirectoryResponse(
        List<SourceDirectoryItem> items,
        long total
) {

    public record SourceDirectoryItem(
            @JsonProperty("source_id") String sourceId,
            String name,
            @JsonProperty("channel_key") String channelKey,
            String region,
            @JsonProperty("connector_type") String connectorType,
            String status,
            @JsonProperty("last_fetched_at") Instant lastFetchedAt,
            @JsonProperty("recent_event_count_7d") long recentEventCount7d
    ) {
    }
}
