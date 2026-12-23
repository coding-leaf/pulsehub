package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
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
        @JsonProperty("items") List<EventListItemResponse> items,
        @JsonProperty("search_meta") @JsonInclude(JsonInclude.Include.NON_NULL) SearchMeta searchMeta
) {

    /**
     * Backward-compatible 4-arg constructor for pre-Slice-3 callers and tests.
     */
    public EventPageResponse(int page, int pageSize, long total, List<EventListItemResponse> items) {
        this(page, pageSize, total, items, null);
    }

    public record SearchMeta(
            String mode,
            @JsonProperty("query_blocked") boolean queryBlocked
    ) {
    }
}
