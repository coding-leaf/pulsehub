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
        @JsonProperty("channel_type") String channelType,
        @JsonProperty("match_score") double matchScore,
        @JsonProperty("matched_terms") List<String> matchedTerms,
        @JsonProperty("status") String status,
        @JsonProperty("attempt_count") int attemptCount,
        @JsonProperty("error_message") String errorMessage,
        @JsonProperty("is_read") boolean isRead,
        @JsonProperty("read_at") Instant readAt,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("alert_type") String alertType,
        @JsonProperty("alert_reason") String alertReason
) {

    /**
     * Backward-compatible 16-arg constructor for pre-Slice-4 callers and tests.
     */
    public NotificationItemResponse(
            String deliveryId,
            String radarId,
            String radarName,
            String eventId,
            String eventTitle,
            String eventSummaryLead,
            String channelKey,
            String channelType,
            double matchScore,
            List<String> matchedTerms,
            String status,
            int attemptCount,
            String errorMessage,
            boolean isRead,
            Instant readAt,
            Instant createdAt
    ) {
        this(
                deliveryId, radarId, radarName, eventId, eventTitle, eventSummaryLead,
                channelKey, channelType, matchScore, matchedTerms, status, attemptCount,
                errorMessage, isRead, readAt, createdAt, "new_match", null
        );
    }

    /**
     * Backward-compatible 13-arg constructor for pre-Slice-10 callers and tests.
     */
    public NotificationItemResponse(
            String deliveryId,
            String radarId,
            String radarName,
            String eventId,
            String eventTitle,
            String eventSummaryLead,
            String channelKey,
            double matchScore,
            List<String> matchedTerms,
            String status,
            boolean isRead,
            Instant readAt,
            Instant createdAt
    ) {
        this(
                deliveryId, radarId, radarName, eventId, eventTitle, eventSummaryLead,
                channelKey, "in_app", matchScore, matchedTerms, status, 1, null,
                isRead, readAt, createdAt
        );
    }
}
