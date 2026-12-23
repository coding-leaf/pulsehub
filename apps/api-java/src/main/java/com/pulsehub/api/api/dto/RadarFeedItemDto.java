package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RadarFeedItemDto(
        @JsonProperty("delivery_id") String deliveryId,
        @JsonProperty("event_id") String eventId,
        @JsonProperty("title") String title,
        @JsonProperty("summary_lead") String summaryLead,
        @JsonProperty("cover_image_url") String coverImageUrl,
        @JsonProperty("channel_key") String channelKey,
        @JsonProperty("source_names") List<String> sourceNames,
        @JsonProperty("article_count") int articleCount,
        @JsonProperty("distinct_sources") int distinctSources,
        @JsonProperty("heat_score") double heatScore,
        @JsonProperty("match_score") double matchScore,
        @JsonProperty("matched_terms") List<String> matchedTerms,
        @JsonProperty("is_new") boolean isNew,
        @JsonProperty("matched_at") Instant matchedAt,
        @JsonProperty("published_at") Instant publishedAt,
        @JsonProperty("alert_type") String alertType,
        @JsonProperty("alert_reason") String alertReason
) {

    /**
     * Backward-compatible 15-arg constructor for pre-Slice-4 callers and tests.
     */
    public RadarFeedItemDto(
            String deliveryId,
            String eventId,
            String title,
            String summaryLead,
            String coverImageUrl,
            String channelKey,
            List<String> sourceNames,
            int articleCount,
            int distinctSources,
            double heatScore,
            double matchScore,
            List<String> matchedTerms,
            boolean isNew,
            Instant matchedAt,
            Instant publishedAt
    ) {
        this(
                deliveryId, eventId, title, summaryLead, coverImageUrl, channelKey,
                sourceNames, articleCount, distinctSources, heatScore, matchScore,
                matchedTerms, isNew, matchedAt, publishedAt, "new_match", null
        );
    }
}
