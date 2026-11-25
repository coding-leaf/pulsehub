package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Compliance channel item aligned with contracts/openapi-skeleton.yaml (v0.2).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ChannelResponse(
        @JsonProperty("channel_key") String channelKey,
        @JsonProperty("display_name") String displayName,
        @JsonProperty("description") String description,
        @JsonProperty("sort_order") int sortOrder,
        @JsonProperty("enabled") boolean enabled
) {
}
