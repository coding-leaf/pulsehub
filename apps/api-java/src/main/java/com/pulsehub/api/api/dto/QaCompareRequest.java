package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record QaCompareRequest(
        @NotNull @Size(min = 2, max = 5) @JsonProperty("event_ids") List<String> eventIds,
        @Size(max = 200) String focus
) {
}
