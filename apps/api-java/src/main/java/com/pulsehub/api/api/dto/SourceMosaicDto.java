package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Multi-source complementary perspective item.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record SourceMosaicDto(
        @JsonProperty("source_id") String sourceId,
        @JsonProperty("source_name") String sourceName,
        @JsonProperty("angle") String angle,
        @JsonProperty("cite_id") String citeId
) {
}
