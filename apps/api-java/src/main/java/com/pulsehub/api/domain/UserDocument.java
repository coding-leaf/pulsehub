package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * User account, RBAC role, and plan tier document aligned with contracts/mongodb-schema.md (v0.3).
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
        @Field("schema_version") String schemaVersion
) {
}
