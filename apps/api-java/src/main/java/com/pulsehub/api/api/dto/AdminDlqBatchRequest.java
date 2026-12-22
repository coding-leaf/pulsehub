package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

public record AdminDlqBatchRequest(
        @JsonProperty("entry_ids")
        @NotEmpty
        @Size(min = 1, max = 50)
        List<String> entryIds
) {
}
