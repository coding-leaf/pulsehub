package com.pulsehub.api.domain;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Plan upgrade and reference revenue ledger document aligned with contracts/mongodb-schema.md (v0.10).
 */
@Document(collection = "plan_orders")
public record PlanOrderDocument(
        @Id String id,
        @Indexed(unique = true) @Field("order_id") String orderId,
        @Field("user_id") String userId,
        @Field("user_email") String userEmail,
        @Field("workspace_id") String workspaceId,
        @Field("source") String source,
        @Field("code_id") String codeId,
        @Field("batch_id") String batchId,
        @Field("code_masked") String codeMasked,
        @Field("from_plan_tier") String fromPlanTier,
        @Field("to_plan_tier") String toPlanTier,
        @Field("duration_days") int durationDays,
        @Field("effective_from") Instant effectiveFrom,
        @Field("effective_until") Instant effectiveUntil,
        @Field("reference_price_cny") double referencePriceCny,
        @Field("status") String status,
        @Field("created_at") Instant createdAt,
        @Field("schema_version") String schemaVersion
) {

    public static final String COLLECTION = "plan_orders";
    public static final String CURRENT_SCHEMA_VERSION = "1.0";
    public static final String SOURCE_REDEMPTION_CODE = "redemption_code";
    public static final String SOURCE_ADMIN_GRANT = "admin_grant";
    public static final String STATUS_COMPLETED = "completed";

    @PersistenceCreator
    public PlanOrderDocument {
    }
}
