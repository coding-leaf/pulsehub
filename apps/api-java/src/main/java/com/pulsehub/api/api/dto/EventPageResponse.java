package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

/**
 * Paginated event list response payload.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record EventPageResponse(
        @JsonProperty("page") int page,
        @JsonProperty("page_size") int pageSize,
        @JsonProperty("total") long total,
        @JsonProperty("items") List<EventListItemResponse> items
) {
}
