package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

/**
 * Single event heat time-series response payload aligned with contracts/openapi-skeleton.yaml (v0.4).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EventTrendResponse(
        @JsonProperty("event_id") String eventId,
        @JsonProperty("channel_key") String channelKey,
        @JsonProperty("points") List<EventTrendPointDto> points
) {
}
