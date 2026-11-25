package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RadarTrackFromEventResponse(
        @JsonProperty("radar") RadarResponse radar,
        @JsonProperty("already_tracked") boolean alreadyTracked
) {
}
