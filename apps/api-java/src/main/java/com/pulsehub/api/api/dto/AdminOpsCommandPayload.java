package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminOpsCommandPayload(
        @JsonProperty("command_id") String commandId,
        @JsonProperty("event_type") String eventType,
        @JsonProperty("source_id") String sourceId,
        @JsonProperty("accepted") boolean accepted
) {
}
