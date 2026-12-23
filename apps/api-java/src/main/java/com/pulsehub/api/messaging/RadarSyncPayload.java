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
        @JsonProperty("enabled") boolean enabled,
        @JsonProperty("exclude_keywords") List<String> excludeKeywords,
        @JsonProperty("include_sources") List<String> includeSources,
        @JsonProperty("exclude_sources") List<String> excludeSources
) {
    /**
     * Backward-compatible 9-arg constructor for pre-noise-filter callers and tests.
     */
    public RadarSyncPayload(
            String radarId,
            String userId,
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> channelKeys,
            double minMatchScore,
            boolean enabled
    ) {
        this(
                radarId, userId, name, semanticQuery, keywords, entities, channelKeys,
                minMatchScore, enabled, List.of(), List.of(), List.of()
        );
    }
}
