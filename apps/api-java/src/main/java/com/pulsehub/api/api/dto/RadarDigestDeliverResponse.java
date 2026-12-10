package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RadarDigestDeliverResponse(
        @JsonProperty("delivered_channels") int deliveredChannels,
        @JsonProperty("skipped_channels") int skippedChannels,
        @JsonProperty("digest") RadarDigestResponse digest
) {
}
