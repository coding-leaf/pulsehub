package com.pulsehub.api.domain;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * User notification channel configuration aligned with contracts/mongodb-schema.md (v0.3).
 */
@Document(collection = "notification_channels")
public record NotificationChannelDocument(
        @Id String id,
        @Indexed(unique = true) @Field("channel_config_id") String channelConfigId,
        @Field("user_id") String userId,
        @Field("workspace_id") String workspaceId,
        @Field("channel_type") String channelType,
        @Field("label") String label,
        @Field("target_masked") String targetMasked,
        @Field("target_encrypted") String targetEncrypted,
        @Field("enabled") boolean enabled,
        @Field("verified") boolean verified,
        @Field("created_at") Instant createdAt,
        @Field("updated_at") Instant updatedAt,
        @Field("schema_version") String schemaVersion
) {
    public static final String CURRENT_SCHEMA_VERSION = "1.0";
}
