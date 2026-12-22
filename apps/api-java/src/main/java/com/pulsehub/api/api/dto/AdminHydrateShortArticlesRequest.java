package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

public record AdminHydrateShortArticlesRequest(
        @Min(1) @Max(200) Integer limit,
        @JsonProperty("source_id") @Size(max = 64) String sourceId
) {
}
