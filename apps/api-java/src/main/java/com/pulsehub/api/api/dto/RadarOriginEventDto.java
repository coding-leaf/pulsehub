package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RadarOriginEventDto(
        @JsonProperty("event_id") String eventId,
        @JsonProperty("title") String title,
        @JsonProperty("channel_key") String channelKey
) {
}
