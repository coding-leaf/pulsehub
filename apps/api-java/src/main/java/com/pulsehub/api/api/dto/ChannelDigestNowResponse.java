package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ChannelDigestNowResponse(
        @JsonProperty("delivered") boolean delivered,
        @JsonProperty("event_count") int eventCount,
        @JsonProperty("radar_count") int radarCount,
        @JsonProperty("message") String message
) {
}
