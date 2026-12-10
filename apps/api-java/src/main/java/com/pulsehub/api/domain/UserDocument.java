package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * User account, RBAC role, plan tier, and session-version document aligned with contracts/mongodb-schema.md (v0.7).
 */
@Document(collection = "users")
public record UserDocument(
        @Id String id,
        @Indexed(unique = true) @Field("user_id") String userId,
        @Field("workspace_id") String workspaceId,
        @Indexed(unique = true) @Field("email") String email,
        @Field("display_name") String displayName,
        @Field("password_hash") String passwordHash,
        @Field("role") String role,
        @Field("plan_tier") String planTier,
        @Field("preferred_channels") List<String> preferredChannels,
        @Indexed(unique = true, sparse = true) @Field("rss_token") String rssToken,
        @Field("status") String status,
        @Field("created_at") Instant createdAt,
        @Field("updated_at") Instant updatedAt,
        @Field("schema_version") String schemaVersion,
        @Field("email_verified") Boolean emailVerified,
        @Field("token_version") Long tokenVersion,
        @Field("password_updated_at") Instant passwordUpdatedAt
) {

    @PersistenceCreator
    public UserDocument {
    }

    public UserDocument(
            String id,
            String userId,
            String workspaceId,
            String email,
            String displayName,
            String passwordHash,
            String role,
            String planTier,
            List<String> preferredChannels,
            String rssToken,
            String status,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion
    ) {
        this(
                id,
                userId,
                workspaceId,
                email,
                displayName,
                passwordHash,
                role,
                planTier,
                preferredChannels,
                rssToken,
                status,
                createdAt,
                updatedAt,
                schemaVersion,
                Boolean.TRUE,
                1L,
                null
        );
    }

    public boolean effectiveEmailVerified() {
        return emailVerified == null || emailVerified;
    }

    public long effectiveTokenVersion() {
        return (tokenVersion == null || tokenVersion <= 0L) ? 1L : tokenVersion;
    }
}
