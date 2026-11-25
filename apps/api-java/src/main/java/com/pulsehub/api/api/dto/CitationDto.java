package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Original article citation with verbatim quote for source highlighting.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CitationDto(
        @JsonProperty("cite_id") String citeId,
        @JsonProperty("article_id") String articleId,
        @JsonProperty("url") String url,
        @JsonProperty("source_name") String sourceName,
        @JsonProperty("title") String title,
        @JsonProperty("verbatim_quote") String verbatimQuote
) {
}
