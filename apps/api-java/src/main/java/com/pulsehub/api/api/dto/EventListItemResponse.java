package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

/**
 * Public plaza event card DTO aligned with contracts/openapi-skeleton.yaml (v0.2).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EventListItemResponse(
        @JsonProperty("event_id") String eventId,
        @JsonProperty("cluster_id") String clusterId,
        @JsonProperty("channel_key") String channelKey,
        @JsonProperty("title") String title,
        @JsonProperty("summary_lead") String summaryLead,
        @JsonProperty("cover_image_url") String coverImageUrl,
        @JsonProperty("summary_status") String summaryStatus,
        @JsonProperty("article_count") int articleCount,
        @JsonProperty("distinct_sources") int distinctSources,
        @JsonProperty("source_names") List<String> sourceNames,
        @JsonProperty("heat_score") double heatScore,
        @JsonProperty("published_at") Instant publishedAt,
        @JsonProperty("updated_at") Instant updatedAt
) {
}
