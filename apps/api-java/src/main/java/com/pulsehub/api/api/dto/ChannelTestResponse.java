package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ChannelTestResponse(
        @JsonProperty("channel_config_id") String channelConfigId,
        @JsonProperty("channel_type") String channelType,
        @JsonProperty("delivered") boolean delivered,
        @JsonProperty("message") String message
) {
}
