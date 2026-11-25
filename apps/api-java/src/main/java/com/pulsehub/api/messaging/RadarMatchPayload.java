package com.pulsehub.api.messaging;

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
        @JsonProperty("idempotency_key") String idempotencyKey
) {
}
