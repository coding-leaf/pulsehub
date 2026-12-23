package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.List;

public record RadarPreviewRequest(
        @Size(max = 60) String name,
        @JsonProperty("semantic_query") @Size(max = 300) String semanticQuery,
        @Size(max = 20) List<@Size(max = 32) String> keywords,
        @Size(max = 20) List<@Size(max = 32) String> entities,
        @JsonProperty("channel_keys") List<String> channelKeys,
        @JsonProperty("min_match_score") @DecimalMin("0.40") @DecimalMax("0.95") Double minMatchScore,
        @Min(1) @Max(720) Integer hours,
        @Min(1) @Max(30) Integer limit
) {
}
