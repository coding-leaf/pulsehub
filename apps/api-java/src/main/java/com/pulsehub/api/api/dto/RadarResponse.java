package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RadarResponse(
        @JsonProperty("radar_id") String radarId,
        @JsonProperty("name") String name,
        @JsonProperty("semantic_query") String semanticQuery,
        @JsonProperty("keywords") List<String> keywords,
        @JsonProperty("entities") List<String> entities,
        @JsonProperty("channel_keys") List<String> channelKeys,
        @JsonProperty("min_match_score") double minMatchScore,
        @JsonProperty("enabled") boolean enabled,
        @JsonProperty("last_matched_at") Instant lastMatchedAt,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("updated_at") Instant updatedAt
) {
}
