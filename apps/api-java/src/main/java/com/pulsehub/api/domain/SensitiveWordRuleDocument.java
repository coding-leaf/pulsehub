package com.pulsehub.api.domain;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Dynamic sensitive-word, allow-context, and finance-advice rule managed via Admin Compliance API.
 * Collection: {@code sensitive_word_rules}.
 */
@Document(collection = "sensitive_word_rules")
public record SensitiveWordRuleDocument(
        @Id String id,
        @Field("rule_id") String ruleId,
        @Field("term") String term,
        @Field("rule_type") String ruleType,
        @Field("category") String category,
        @Field("enabled") boolean enabled,
        @Field("note") String note,
        @Field("created_by") String createdBy,
        @Field("created_at") Instant createdAt,
        @Field("updated_at") Instant updatedAt,
        @Field("schema_version") String schemaVersion
) {

    public static final String RULE_TYPE_BLOCK = "block";
    public static final String RULE_TYPE_ALLOW_CONTEXT = "allow_context";
    public static final String RULE_TYPE_FINANCE_ADVICE = "finance_advice";
    public static final String CURRENT_SCHEMA_VERSION = "1.0";

    public SensitiveWordRuleDocument withUpdate(
            boolean nextEnabled,
            String nextCategory,
            String nextNote,
            Instant nextUpdatedAt
    ) {
        return new SensitiveWordRuleDocument(
                id,
                ruleId,
                term,
                ruleType,
                nextCategory,
                nextEnabled,
                nextNote,
                createdBy,
                createdAt,
                nextUpdatedAt,
                schemaVersion != null ? schemaVersion : CURRENT_SCHEMA_VERSION
        );
    }
}
