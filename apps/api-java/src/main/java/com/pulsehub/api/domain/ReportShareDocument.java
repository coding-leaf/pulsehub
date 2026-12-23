package com.pulsehub.api.domain;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * External read-only share link document for {@code intel_reports} (contracts/mongodb-schema.md v0.12).
 * Stores only SHA-256 {@code token_hash} and optional salted SHA-256 {@code passcode_hash}.
 */
@Document(collection = "report_shares")
public record ReportShareDocument(
        @Id String id,
        @Indexed(unique = true) @Field("share_id") String shareId,
        @Field("report_id") String reportId,
        @Field("user_id") String userId,
        @Field("token_prefix") String tokenPrefix,
        @Indexed(unique = true) @Field("token_hash") String tokenHash,
        @Field("passcode_required") boolean passcodeRequired,
        @Field("passcode_hash") String passcodeHash,
        @Field("status") String status,
        @Field("expires_at") Instant expiresAt,
        @Field("view_count") long viewCount,
        @Field("last_viewed_at") Instant lastViewedAt,
        @Field("revoked_at") Instant revokedAt,
        @Field("created_at") Instant createdAt,
        @Field("schema_version") String schemaVersion
) {

    public static final String COLLECTION = "report_shares";
    public static final String CURRENT_SCHEMA_VERSION = "1.0";
    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_REVOKED = "revoked";

    @PersistenceCreator
    public ReportShareDocument {
    }

    public boolean isActive() {
        return STATUS_ACTIVE.equals(status);
    }

    public boolean isExpiredAt(Instant now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }
}
