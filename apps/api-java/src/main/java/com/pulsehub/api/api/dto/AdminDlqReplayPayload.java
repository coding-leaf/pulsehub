package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminDlqReplayPayload(
        @JsonProperty("entry_id") String entryId,
        @JsonProperty("origin_stream") String originStream,
        @JsonProperty("replayed_entry_id") String replayedEntryId,
        @JsonProperty("replayed") boolean replayed
) {
}
