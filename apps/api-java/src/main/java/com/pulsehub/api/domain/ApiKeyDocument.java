package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Scoped OpenAPI Key document aligned with contracts/mongodb-schema.md (v0.11).
 * Stores ONLY the SHA-256 hash and masked prefix; plaintext keys are NEVER persisted.
 */
@Document(collection = "api_keys")
public record ApiKeyDocument(
        @Id String id,
        @Indexed(unique = true) @Field("key_id") String keyId,
        @Field("user_id") String userId,
        @Field("workspace_id") String workspaceId,
        @Field("name") String name,
        @Field("key_prefix") String keyPrefix,
        @Field("key_masked") String keyMasked,
        @Indexed(unique = true) @Field("key_hash") String keyHash,
        @Field("scopes") List<String> scopes,
        @Field("status") String status,
        @Field("expires_at") Instant expiresAt,
        @Field("last_used_at") Instant lastUsedAt,
        @Field("request_count") long requestCount,
        @Field("revoked_at") Instant revokedAt,
        @Field("created_at") Instant createdAt,
        @Field("schema_version") String schemaVersion
) {

    public static final String COLLECTION = "api_keys";
    public static final String CURRENT_SCHEMA_VERSION = "1.0";
    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_REVOKED = "revoked";

    @PersistenceCreator
    public ApiKeyDocument {
    }

    public boolean isActive() {
        return STATUS_ACTIVE.equals(status);
    }

    public boolean isExpiredAt(Instant now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }
}
