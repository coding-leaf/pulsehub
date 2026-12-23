package com.pulsehub.api.domain;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * B2B seat redemption code document aligned with contracts/mongodb-schema.md (v0.10).
 * Stores ONLY the SHA-256 hash and masked display value; plaintext codes are NEVER persisted.
 */
@Document(collection = "redemption_codes")
public record RedemptionCodeDocument(
        @Id String id,
        @Indexed(unique = true) @Field("code_id") String codeId,
        @Field("batch_id") String batchId,
        @Indexed(unique = true) @Field("code_hash") String codeHash,
        @Field("code_masked") String codeMasked,
        @Field("target_plan_tier") String targetPlanTier,
        @Field("duration_days") int durationDays,
        @Field("seat_note") String seatNote,
        @Field("status") String status,
        @Field("expires_at") Instant expiresAt,
        @Field("redeemed_by_user_id") String redeemedByUserId,
        @Field("redeemed_by_email") String redeemedByEmail,
        @Field("redeemed_at") Instant redeemedAt,
        @Field("revoked_by") String revokedBy,
        @Field("revoked_at") Instant revokedAt,
        @Field("revoke_reason") String revokeReason,
        @Field("created_by") String createdBy,
        @Field("created_at") Instant createdAt,
        @Field("schema_version") String schemaVersion
) {

    public static final String COLLECTION = "redemption_codes";
    public static final String CURRENT_SCHEMA_VERSION = "1.0";
    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_REDEEMED = "redeemed";
    public static final String STATUS_REVOKED = "revoked";
    public static final String STATUS_EXPIRED = "expired";

    @PersistenceCreator
    public RedemptionCodeDocument {
    }

    public String effectiveStatus(Instant now) {
        if (STATUS_ACTIVE.equals(status) && expiresAt != null && !expiresAt.isAfter(now)) {
            return STATUS_EXPIRED;
        }
        return status != null ? status : STATUS_EXPIRED;
    }
}
