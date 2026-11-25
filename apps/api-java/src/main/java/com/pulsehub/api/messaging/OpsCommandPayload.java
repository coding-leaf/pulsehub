package com.pulsehub.api.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Payload for {@code pulse:ops_commands} stream events aligned with
 * {@code contracts/fixtures/stream_ops_command.json} (v1.0).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OpsCommandPayload(
        @JsonProperty("command_id") String commandId,
        @JsonProperty("source_id") String sourceId,
        @JsonProperty("days") Integer days,
        @JsonProperty("operator_id") String operatorId
) {
}
