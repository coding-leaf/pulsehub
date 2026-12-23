package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * User account, RBAC role, plan tier, and session-version document aligned with contracts/mongodb-schema.md (v0.10).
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
        @Field("password_updated_at") Instant passwordUpdatedAt,
        @Field("plan_expires_at") Instant planExpiresAt
) {

    public static final String CURRENT_SCHEMA_VERSION = "1.0";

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
            String schemaVersion,
            Boolean emailVerified,
            Long tokenVersion,
            Instant passwordUpdatedAt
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
                emailVerified,
                tokenVersion,
                passwordUpdatedAt,
                null
        );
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
                null,
                null
        );
    }

    public boolean effectiveEmailVerified() {
        return emailVerified == null || emailVerified;
    }

    public long effectiveTokenVersion() {
        return (tokenVersion == null || tokenVersion <= 0L) ? 1L : tokenVersion;
    }

    public UserDocument withPassword(String newPasswordHash, long nextTokenVersion, boolean verified, Instant now) {
        return new UserDocument(
                id, userId, workspaceId, email, displayName, newPasswordHash, role, planTier,
                preferredChannels, rssToken, status, createdAt, now, CURRENT_SCHEMA_VERSION,
                verified, nextTokenVersion, now, planExpiresAt
        );
    }

    public UserDocument withDisplayName(String newDisplayName, Instant now) {
        return new UserDocument(
                id, userId, workspaceId, email, newDisplayName, passwordHash, role, planTier,
                preferredChannels, rssToken, status, createdAt, now, CURRENT_SCHEMA_VERSION,
                effectiveEmailVerified(), effectiveTokenVersion(), passwordUpdatedAt, planExpiresAt
        );
    }

    public UserDocument withRssToken(String newRssToken, Instant now) {
        return new UserDocument(
                id, userId, workspaceId, email, displayName, passwordHash, role, planTier,
                preferredChannels, newRssToken, status, createdAt, now, CURRENT_SCHEMA_VERSION,
                effectiveEmailVerified(), effectiveTokenVersion(), passwordUpdatedAt, planExpiresAt
        );
    }

    public UserDocument withPlan(String newPlanTier, Instant newPlanExpiresAt, Instant now) {
        return new UserDocument(
                id, userId, workspaceId, email, displayName, passwordHash, role, newPlanTier,
                preferredChannels, rssToken, status, createdAt, now,
                schemaVersion != null ? schemaVersion : CURRENT_SCHEMA_VERSION,
                effectiveEmailVerified(), effectiveTokenVersion(), passwordUpdatedAt, newPlanExpiresAt
        );
    }

    public UserDocument withGovernanceUpdate(String newRole, String newPlanTier, String newStatus, long nextTokenVersion, Instant now) {
        return withGovernanceUpdate(newRole, newPlanTier, planExpiresAt, newStatus, nextTokenVersion, now);
    }

    public UserDocument withGovernanceUpdate(
            String newRole,
            String newPlanTier,
            Instant newPlanExpiresAt,
            String newStatus,
            long nextTokenVersion,
            Instant now
    ) {
        return new UserDocument(
                id, userId, workspaceId, email, displayName, passwordHash, newRole, newPlanTier,
                preferredChannels, rssToken, newStatus, createdAt, now,
                schemaVersion != null ? schemaVersion : CURRENT_SCHEMA_VERSION,
                effectiveEmailVerified(), nextTokenVersion, passwordUpdatedAt, newPlanExpiresAt
        );
    }

    public UserDocument withTokenVersion(long nextTokenVersion, Instant now) {
        return new UserDocument(
                id, userId, workspaceId, email, displayName, passwordHash, role, planTier,
                preferredChannels, rssToken, status, createdAt, now,
                schemaVersion != null ? schemaVersion : CURRENT_SCHEMA_VERSION,
                effectiveEmailVerified(), nextTokenVersion, passwordUpdatedAt, planExpiresAt
        );
    }

    public UserDocument withBootstrapAdmin(String ensuredRssToken, Instant now) {
        return new UserDocument(
                id, userId, workspaceId != null ? workspaceId : userId, email, displayName, passwordHash,
                "admin", planTier != null ? planTier : "pro",
                preferredChannels != null ? preferredChannels : List.of(),
                ensuredRssToken, "active", createdAt != null ? createdAt : now, now,
                CURRENT_SCHEMA_VERSION, Boolean.TRUE, effectiveTokenVersion(), passwordUpdatedAt, planExpiresAt
        );
    }
}
