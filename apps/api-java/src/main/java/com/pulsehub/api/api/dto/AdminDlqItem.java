package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminDlqItem(
        @JsonProperty("entry_id") String entryId,
        @JsonProperty("origin_stream") String originStream,
        @JsonProperty("origin_entry_id") String originEntryId,
        @JsonProperty("error") String error,
        @JsonProperty("attempts") int attempts,
        @JsonProperty("occurred_at") String occurredAt,
        @JsonProperty("trace_id") String traceId
) {
}
