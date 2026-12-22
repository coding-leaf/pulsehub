package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record AdminOpsAlertTestPayload(
        @JsonProperty("sent") boolean sent,
        @JsonProperty("channels_attempted") int channelsAttempted,
        @JsonProperty("channels_succeeded") int channelsSucceeded,
        @JsonProperty("detail") String detail
) {
}
