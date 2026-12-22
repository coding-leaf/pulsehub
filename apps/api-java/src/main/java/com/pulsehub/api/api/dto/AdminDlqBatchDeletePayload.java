package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record AdminDlqBatchDeletePayload(
        @JsonProperty("requested") int requested,
        @JsonProperty("deleted") long deleted
) {
}
