package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record AdminDlqBatchReplayPayload(
        @JsonProperty("requested") int requested,
        @JsonProperty("succeeded") int succeeded,
        @JsonProperty("failed") int failed,
        @JsonProperty("errors") List<EntryError> errors
) {

    public record EntryError(
            @JsonProperty("entry_id") String entryId,
            @JsonProperty("error") String error
    ) {
    }
}
