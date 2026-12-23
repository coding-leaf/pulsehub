package com.pulsehub.api.messaging;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

/**
 * Payload schema for {@code pulse:radar_matches} aligned with contracts/fixtures/stream_radar_match.json.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RadarMatchPayload(
        @JsonProperty("radar_id") String radarId,
        @JsonProperty("user_id") String userId,
        @JsonProperty("event_id") String eventId,
        @JsonProperty("channel_key") String channelKey,
        @JsonProperty("match_score") double matchScore,
        @JsonProperty("matched_terms") List<String> matchedTerms,
        @JsonProperty("idempotency_key") String idempotencyKey,
        @JsonProperty("alert_type") String alertType,
        @JsonProperty("alert_reason") String alertReason,
        @JsonProperty("is_backfill") Boolean isBackfill
) {

    public static final String ALERT_NEW_MATCH = "new_match";
    public static final String ALERT_EVOLUTION_UPDATE = "evolution_update";
    public static final String ALERT_HEAT_SPIKE = "heat_spike";

    /**
     * Backward-compatible 9-arg constructor for callers and tests without {@code is_backfill}.
     */
    public RadarMatchPayload(
            String radarId,
            String userId,
            String eventId,
            String channelKey,
            double matchScore,
            List<String> matchedTerms,
            String idempotencyKey,
            String alertType,
            String alertReason
    ) {
        this(radarId, userId, eventId, channelKey, matchScore, matchedTerms, idempotencyKey,
                alertType, alertReason, null);
    }

    /**
     * Backward-compatible 7-arg constructor for pre-Slice-4 callers and tests.
     */
    public RadarMatchPayload(
            String radarId,
            String userId,
            String eventId,
            String channelKey,
            double matchScore,
            List<String> matchedTerms,
            String idempotencyKey
    ) {
        this(radarId, userId, eventId, channelKey, matchScore, matchedTerms, idempotencyKey,
                ALERT_NEW_MATCH, null, null);
    }

    public String effectiveAlertType() {
        return (alertType == null || alertType.isBlank()) ? ALERT_NEW_MATCH : alertType.trim();
    }

    @JsonIgnore
    public boolean isBackfillMatch() {
        return Boolean.TRUE.equals(isBackfill);
    }
}
