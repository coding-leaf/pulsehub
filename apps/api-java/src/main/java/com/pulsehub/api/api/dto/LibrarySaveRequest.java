package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

public record LibrarySaveRequest(
        @NotBlank @JsonProperty("event_id") String eventId,
        @Size(max = 32) String folder,
        @Size(max = 10) List<@Size(max = 24) String> tags,
        @Size(max = 1000) String note,
        Boolean pinned
) {
}
