package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record LibraryStatusResponse(
        @JsonProperty("saved_event_ids") List<String> savedEventIds
) {
}
