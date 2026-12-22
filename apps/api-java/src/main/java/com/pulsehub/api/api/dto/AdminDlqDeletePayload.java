package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record AdminDlqDeletePayload(
        @JsonProperty("entry_id") String entryId,
        @JsonProperty("deleted") boolean deleted
) {
}
