package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

/**
 * Response payload for {@code GET /api/v1/open/radars}.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OpenRadarsResponse(
        @JsonProperty("items") List<RadarResponse> items
) {
}
