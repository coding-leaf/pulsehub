package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;

public record RelatedEventsResponse(
        List<RelatedEventItem> items
) {

    public record RelatedEventItem(
            @JsonProperty("event_id") String eventId,
            @JsonProperty("cluster_id") String clusterId,
            String title,
            @JsonProperty("summary_lead") String summaryLead,
            @JsonProperty("channel_key") String channelKey,
            @JsonProperty("heat_score") double heatScore,
            @JsonProperty("source_count") int sourceCount,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("similarity_score") double similarityScore,
            @JsonProperty("relation_reason") String relationReason
    ) {
    }
}
