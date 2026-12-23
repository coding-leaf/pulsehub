package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;

public record SavedEventItemResponse(
        @JsonProperty("saved_id") String savedId,
        @JsonProperty("event_id") String eventId,
        @JsonProperty("cluster_id") String clusterId,
        String folder,
        List<String> tags,
        String note,
        boolean pinned,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("updated_at") Instant updatedAt,
        EventSummary event
) {

    public record EventSummary(
            @JsonProperty("event_id") String eventId,
            @JsonProperty("cluster_id") String clusterId,
            String title,
            @JsonProperty("summary_lead") String summaryLead,
            @JsonProperty("channel_key") String channelKey,
            @JsonProperty("heat_score") double heatScore,
            @JsonProperty("source_count") int sourceCount,
            @JsonProperty("source_names") List<String> sourceNames,
            @JsonProperty("cover_image_url") String coverImageUrl,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("summary_status") String summaryStatus
    ) {
    }
}
