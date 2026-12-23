package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record AdminComplianceTestResponse(
        boolean blocked,
        String action,
        @JsonProperty("hard_block_matches") List<HardBlockHit> hardBlockMatches,
        @JsonProperty("finance_advice_matches") List<String> financeAdviceMatches,
        @JsonProperty("leader_mentions") List<String> leaderMentions,
        @JsonProperty("sanitized_text") String sanitizedText
) {

    public record HardBlockHit(
            String term,
            String category,
            String source
    ) {
    }
}
