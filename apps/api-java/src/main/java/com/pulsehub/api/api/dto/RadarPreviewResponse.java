package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;

public record RadarPreviewResponse(
        @JsonProperty("evaluated_event_count") int evaluatedEventCount,
        @JsonProperty("matched_count") int matchedCount,
        @JsonProperty("effective_terms") List<String> effectiveTerms,
        @JsonProperty("ignored_terms") List<IgnoredTerm> ignoredTerms,
        List<String> warnings,
        List<PreviewMatch> matches
) {

    public record IgnoredTerm(
            String term,
            String reason,
            String message
    ) {
    }

    public record PreviewMatch(
            @JsonProperty("event_id") String eventId,
            @JsonProperty("cluster_id") String clusterId,
            String title,
            @JsonProperty("summary_lead") String summaryLead,
            @JsonProperty("channel_key") String channelKey,
            @JsonProperty("heat_score") double heatScore,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("match_score") double matchScore,
            @JsonProperty("lexical_score") double lexicalScore,
            @JsonProperty("semantic_score") Double semanticScore,
            @JsonProperty("matched_terms") List<String> matchedTerms,
            @JsonProperty("match_reason") String matchReason
    ) {
    }
}
