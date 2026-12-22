package com.pulsehub.api.domain;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Configurable compliance channel skeleton aligned with contracts/mongodb-schema.md.
 * Built-in seed channel keys (configurable in DB): ai_tech, business_industry,
 * policy_macro, global_pulse, general_hot.
 */
@Document(collection = "channels")
public record ChannelDocument(
        @Id String id,
        @Indexed(unique = true) @Field("channel_key") String channelKey,
        @Field("display_name") String displayName,
        @Field("description") String description,
        @Field("sort_order") int sortOrder,
        @Field("enabled") boolean enabled,
        @Field("compliance_policy") CompliancePolicy compliancePolicy,
        @Field("schema_version") String schemaVersion,
        @Field("updated_at") Instant updatedAt
) {

    public static final String CURRENT_SCHEMA_VERSION = "1.0";

    public record CompliancePolicy(
            @Field("forbid_investment_advice") boolean forbidInvestmentAdvice,
            @Field("forbid_stock_recommendation") boolean forbidStockRecommendation
    ) {
    }
}
