package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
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
        @JsonProperty("verbatim_quote") String verbatimQuote,
        @JsonProperty("event_id") @JsonAlias("cluster_id") String eventId
) {

    /**
     * Backward-compatible 6-arg constructor for callers without an explicit {@code event_id}.
     */
    public CitationDto(
            String citeId,
            String articleId,
            String url,
            String sourceName,
            String title,
            String verbatimQuote
    ) {
        this(citeId, articleId, url, sourceName, title, verbatimQuote, null);
    }
}
