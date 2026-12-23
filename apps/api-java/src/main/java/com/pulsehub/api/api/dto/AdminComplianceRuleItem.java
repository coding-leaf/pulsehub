package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

public record AdminComplianceRuleItem(
        @JsonProperty("rule_id") String ruleId,
        String term,
        @JsonProperty("rule_type") String ruleType,
        String category,
        boolean enabled,
        String note,
        @JsonProperty("created_by") String createdBy,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("updated_at") Instant updatedAt
) {
}
