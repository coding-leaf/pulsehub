package com.pulsehub.api.messaging;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

/**
 * Payload schema for {@code pulse:radar_sync} aligned with contracts/fixtures/stream_radar_sync.json.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RadarSyncPayload(
        @JsonProperty("radar_id") String radarId,
        @JsonProperty("user_id") String userId,
        @JsonProperty("name") String name,
        @JsonProperty("semantic_query") String semanticQuery,
        @JsonProperty("keywords") List<String> keywords,
        @JsonProperty("entities") List<String> entities,
        @JsonProperty("channel_keys") List<String> channelKeys,
        @JsonProperty("min_match_score") double minMatchScore,
        @JsonProperty("enabled") boolean enabled
) {
}
