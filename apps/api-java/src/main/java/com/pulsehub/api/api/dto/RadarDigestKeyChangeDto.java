package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RadarDigestKeyChangeDto(
        @JsonProperty("fact") String fact,
        @JsonProperty("event_id") String eventId,
        @JsonProperty("cite_id") String citeId
) {
}
