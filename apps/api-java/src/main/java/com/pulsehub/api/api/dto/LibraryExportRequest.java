package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Size;
import java.util.List;

public record LibraryExportRequest(
        @JsonProperty("saved_ids") List<String> savedIds,
        @Size(max = 32) String folder,
        @Size(max = 80) String title
) {
}
