package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.Set;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * User notification channel configuration aligned with contracts/mongodb-schema.md.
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
        @Field("schema_version") String schemaVersion,
        @Field("push_mode") String pushMode,
        @Field("digest_frequency") String digestFrequency,
        @Field("digest_time") String digestTime,
        @Field("last_digest_sent_day") String lastDigestSentDay,
        @Field("daily_push_limit") Integer dailyPushLimit,
        @Field("quiet_hours_enabled") Boolean quietHoursEnabled,
        @Field("quiet_start") String quietStart,
        @Field("quiet_end") String quietEnd
) {
    public static final String CURRENT_SCHEMA_VERSION = "1.0";
    public static final String PUSH_MODE_REALTIME = "realtime";
    public static final String PUSH_MODE_DIGEST_ONLY = "digest_only";
    public static final String DIGEST_FREQ_DAILY = "daily";
    public static final String DIGEST_FREQ_WEEKDAYS = "weekdays";
    public static final String DIGEST_FREQ_WEEKLY_MONDAY = "weekly_monday";
    public static final String DEFAULT_DIGEST_TIME = "08:30";
    public static final String DEFAULT_QUIET_START = "22:00";
    public static final String DEFAULT_QUIET_END = "08:00";

    public static final Set<String> VALID_PUSH_MODES = Set.of(PUSH_MODE_REALTIME, PUSH_MODE_DIGEST_ONLY);
    public static final Set<String> VALID_DIGEST_FREQUENCIES = Set.of(
            DIGEST_FREQ_DAILY, DIGEST_FREQ_WEEKDAYS, DIGEST_FREQ_WEEKLY_MONDAY
    );

    @PersistenceCreator
    public NotificationChannelDocument {
    }

    /**
     * Backward-compatible 13-arg constructor for pre-policy callers and tests.
     */
    public NotificationChannelDocument(
            String id,
            String channelConfigId,
            String userId,
            String workspaceId,
            String channelType,
            String label,
            String targetMasked,
            String targetEncrypted,
            boolean enabled,
            boolean verified,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion
    ) {
        this(
                id,
                channelConfigId,
                userId,
                workspaceId,
                channelType,
                label,
                targetMasked,
                targetEncrypted,
                enabled,
                verified,
                createdAt,
                updatedAt,
                schemaVersion,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );
    }

    public String effectivePushMode() {
        if (pushMode != null && VALID_PUSH_MODES.contains(pushMode)) {
            return pushMode;
        }
        return "email".equals(channelType) ? PUSH_MODE_DIGEST_ONLY : PUSH_MODE_REALTIME;
    }

    public String effectiveDigestFrequency() {
        if (digestFrequency != null && VALID_DIGEST_FREQUENCIES.contains(digestFrequency)) {
            return digestFrequency;
        }
        return DIGEST_FREQ_DAILY;
    }

    public String effectiveDigestTime() {
        return (digestTime != null && !digestTime.isBlank()) ? digestTime.trim() : DEFAULT_DIGEST_TIME;
    }

    public boolean effectiveQuietHoursEnabled() {
        return Boolean.TRUE.equals(quietHoursEnabled);
    }

    public String effectiveQuietStart() {
        return (quietStart != null && !quietStart.isBlank()) ? quietStart.trim() : DEFAULT_QUIET_START;
    }

    public String effectiveQuietEnd() {
        return (quietEnd != null && !quietEnd.isBlank()) ? quietEnd.trim() : DEFAULT_QUIET_END;
    }
}
