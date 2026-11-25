package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record NotificationItemResponse(
        @JsonProperty("delivery_id") String deliveryId,
        @JsonProperty("radar_id") String radarId,
        @JsonProperty("radar_name") String radarName,
        @JsonProperty("event_id") String eventId,
        @JsonProperty("event_title") String eventTitle,
        @JsonProperty("event_summary_lead") String eventSummaryLead,
        @JsonProperty("channel_key") String channelKey,
        @JsonProperty("match_score") double matchScore,
        @JsonProperty("matched_terms") List<String> matchedTerms,
        @JsonProperty("status") String status,
        @JsonProperty("is_read") boolean isRead,
        @JsonProperty("read_at") Instant readAt,
        @JsonProperty("created_at") Instant createdAt
) {
}
