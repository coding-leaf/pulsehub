package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record AdminSourceDeletePayload(
        @JsonProperty("source_id") String sourceId,
        @JsonProperty("deleted") boolean deleted
) {
}
