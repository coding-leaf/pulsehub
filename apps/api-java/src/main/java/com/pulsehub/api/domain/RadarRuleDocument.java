package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Personal topic radar rule document aligned with contracts/mongodb-schema.md.
 */
@Document(collection = "radar_rules")
public record RadarRuleDocument(
        @Id String id,
        @Indexed(unique = true) @Field("radar_id") String radarId,
        @Field("user_id") String userId,
        @Field("workspace_id") String workspaceId,
        @Field("name") String name,
        @Field("keywords") List<String> keywords,
        @Field("entities") List<String> entities,
        @Field("exclude_keywords") List<String> excludeKeywords,
        @Field("include_sources") List<String> includeSources,
        @Field("exclude_sources") List<String> excludeSources,
        @Field("semantic_query") String semanticQuery,
        @Field("channel_keys") List<String> channelKeys,
        @Field("qdrant_point_id") Long qdrantPointId,
        @Field("min_match_score") double minMatchScore,
        @Field("enabled") boolean enabled,
        @Field("origin_cluster_id") String originClusterId,
        @Field("last_viewed_at") Instant lastViewedAt,
        @Field("last_matched_at") Instant lastMatchedAt,
        @Field("latest_digest") RadarDigestSnapshot latestDigest,
        @Field("digest_schedule_enabled") Boolean digestScheduleEnabled,
        @Field("digest_schedule_time") String digestScheduleTime,
        @Field("last_scheduled_digest_day") String lastScheduledDigestDay,
        @Field("notification_channel_ids") List<String> notificationChannelIds,
        @Field("last_sync_status") String lastSyncStatus,
        @Field("last_synced_at") Instant lastSyncedAt,
        @Field("created_at") Instant createdAt,
        @Field("updated_at") Instant updatedAt,
        @Field("schema_version") String schemaVersion,
        @Field("report_schedule_enabled") Boolean reportScheduleEnabled,
        @Field("report_schedule_frequency") String reportScheduleFrequency,
        @Field("report_schedule_time") String reportScheduleTime,
        @Field("report_schedule_template_type") String reportScheduleTemplateType,
        @Field("report_schedule_custom_template_id") String reportScheduleCustomTemplateId,
        @Field("report_schedule_notify_external") Boolean reportScheduleNotifyExternal,
        @Field("last_scheduled_report_day") String lastScheduledReportDay,
        @Field("report_schedule_writing_style") String reportScheduleWritingStyle,
        @Field("report_schedule_length_tier") String reportScheduleLengthTier,
        @Field("report_schedule_custom_style_note") String reportScheduleCustomStyleNote
) {

    public static final String CURRENT_SCHEMA_VERSION = "1.0";
    public static final String SYNC_STATUS_SYNCED = "synced";
    public static final String SYNC_STATUS_LEXICAL_ONLY = "lexical_only";
    public static final String SYNC_STATUS_PENDING = "pending";
    public static final String REPORT_FREQ_WEEKLY_MONDAY = "weekly_monday";
    public static final String REPORT_FREQ_DAILY = "daily";
    public static final String DEFAULT_REPORT_SCHEDULE_TIME = "09:00";
    public static final String DEFAULT_REPORT_TEMPLATE_TYPE = "weekly_brief";

    @PersistenceCreator
    public RadarRuleDocument {
    }

    public String effectiveSyncStatus() {
        if (lastSyncStatus != null && !lastSyncStatus.isBlank()) {
            return lastSyncStatus;
        }
        return qdrantPointId != null ? SYNC_STATUS_SYNCED : SYNC_STATUS_PENDING;
    }

    public String effectiveReportScheduleFrequency() {
        if (REPORT_FREQ_DAILY.equals(reportScheduleFrequency)) {
            return REPORT_FREQ_DAILY;
        }
        return REPORT_FREQ_WEEKLY_MONDAY;
    }

    public String effectiveReportScheduleTime() {
        return (reportScheduleTime != null && !reportScheduleTime.isBlank())
                ? reportScheduleTime.trim()
                : DEFAULT_REPORT_SCHEDULE_TIME;
    }

    public String effectiveReportScheduleTemplateType() {
        return (reportScheduleTemplateType != null && !reportScheduleTemplateType.isBlank())
                ? reportScheduleTemplateType.trim()
                : DEFAULT_REPORT_TEMPLATE_TYPE;
    }

    public String effectiveReportScheduleLengthTier() {
        return (reportScheduleLengthTier != null && !reportScheduleLengthTier.isBlank())
                ? reportScheduleLengthTier.trim()
                : IntelReportDocument.DEFAULT_LENGTH_TIER;
    }

    /**
     * Backward-compatible 35-arg constructor for pre-report-personalization callers and tests.
     */
    public RadarRuleDocument(
            String id,
            String radarId,
            String userId,
            String workspaceId,
            String name,
            List<String> keywords,
            List<String> entities,
            List<String> excludeKeywords,
            List<String> includeSources,
            List<String> excludeSources,
            String semanticQuery,
            List<String> channelKeys,
            Long qdrantPointId,
            double minMatchScore,
            boolean enabled,
            String originClusterId,
            Instant lastViewedAt,
            Instant lastMatchedAt,
            RadarDigestSnapshot latestDigest,
            Boolean digestScheduleEnabled,
            String digestScheduleTime,
            String lastScheduledDigestDay,
            List<String> notificationChannelIds,
            String lastSyncStatus,
            Instant lastSyncedAt,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion,
            Boolean reportScheduleEnabled,
            String reportScheduleFrequency,
            String reportScheduleTime,
            String reportScheduleTemplateType,
            String reportScheduleCustomTemplateId,
            Boolean reportScheduleNotifyExternal,
            String lastScheduledReportDay
    ) {
        this(
                id, radarId, userId, workspaceId, name, keywords, entities,
                excludeKeywords, includeSources, excludeSources,
                semanticQuery, channelKeys, qdrantPointId, minMatchScore, enabled,
                originClusterId, lastViewedAt, lastMatchedAt, latestDigest,
                digestScheduleEnabled, digestScheduleTime, lastScheduledDigestDay,
                notificationChannelIds, lastSyncStatus, lastSyncedAt, createdAt, updatedAt, schemaVersion,
                reportScheduleEnabled, reportScheduleFrequency, reportScheduleTime,
                reportScheduleTemplateType, reportScheduleCustomTemplateId,
                reportScheduleNotifyExternal, lastScheduledReportDay,
                null, IntelReportDocument.DEFAULT_LENGTH_TIER, null
        );
    }

    /**
     * Backward-compatible 28-arg constructor for pre-report-schedule callers and tests.
     */
    public RadarRuleDocument(
            String id,
            String radarId,
            String userId,
            String workspaceId,
            String name,
            List<String> keywords,
            List<String> entities,
            List<String> excludeKeywords,
            List<String> includeSources,
            List<String> excludeSources,
            String semanticQuery,
            List<String> channelKeys,
            Long qdrantPointId,
            double minMatchScore,
            boolean enabled,
            String originClusterId,
            Instant lastViewedAt,
            Instant lastMatchedAt,
            RadarDigestSnapshot latestDigest,
            Boolean digestScheduleEnabled,
            String digestScheduleTime,
            String lastScheduledDigestDay,
            List<String> notificationChannelIds,
            String lastSyncStatus,
            Instant lastSyncedAt,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion
    ) {
        this(
                id, radarId, userId, workspaceId, name, keywords, entities,
                excludeKeywords, includeSources, excludeSources,
                semanticQuery, channelKeys, qdrantPointId, minMatchScore, enabled,
                originClusterId, lastViewedAt, lastMatchedAt, latestDigest,
                digestScheduleEnabled, digestScheduleTime, lastScheduledDigestDay,
                notificationChannelIds, lastSyncStatus, lastSyncedAt, createdAt, updatedAt, schemaVersion,
                false, REPORT_FREQ_WEEKLY_MONDAY, DEFAULT_REPORT_SCHEDULE_TIME,
                DEFAULT_REPORT_TEMPLATE_TYPE, null, false, null
        );
    }

    /**
     * Backward-compatible 25-arg constructor for pre-noise-filter callers and tests.
     */
    public RadarRuleDocument(
            String id,
            String radarId,
            String userId,
            String workspaceId,
            String name,
            List<String> keywords,
            List<String> entities,
            String semanticQuery,
            List<String> channelKeys,
            Long qdrantPointId,
            double minMatchScore,
            boolean enabled,
            String originClusterId,
            Instant lastViewedAt,
            Instant lastMatchedAt,
            RadarDigestSnapshot latestDigest,
            Boolean digestScheduleEnabled,
            String digestScheduleTime,
            String lastScheduledDigestDay,
            List<String> notificationChannelIds,
            String lastSyncStatus,
            Instant lastSyncedAt,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion
    ) {
        this(
                id, radarId, userId, workspaceId, name, keywords, entities,
                List.of(), List.of(), List.of(),
                semanticQuery, channelKeys, qdrantPointId, minMatchScore, enabled,
                originClusterId, lastViewedAt, lastMatchedAt, latestDigest,
                digestScheduleEnabled, digestScheduleTime, lastScheduledDigestDay,
                notificationChannelIds, lastSyncStatus, lastSyncedAt, createdAt, updatedAt, schemaVersion
        );
    }

    /**
     * Backward-compatible 22-arg constructor for pre-Slice-2 callers and tests.
     */
    public RadarRuleDocument(
            String id,
            String radarId,
            String userId,
            String workspaceId,
            String name,
            List<String> keywords,
            List<String> entities,
            String semanticQuery,
            List<String> channelKeys,
            Long qdrantPointId,
            double minMatchScore,
            boolean enabled,
            String originClusterId,
            Instant lastViewedAt,
            Instant lastMatchedAt,
            RadarDigestSnapshot latestDigest,
            Boolean digestScheduleEnabled,
            String digestScheduleTime,
            String lastScheduledDigestDay,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion
    ) {
        this(
                id, radarId, userId, workspaceId, name, keywords, entities, semanticQuery, channelKeys,
                qdrantPointId, minMatchScore, enabled, originClusterId, lastViewedAt, lastMatchedAt,
                latestDigest, digestScheduleEnabled, digestScheduleTime, lastScheduledDigestDay,
                List.of(), null, null, createdAt, updatedAt, schemaVersion
        );
    }

    /**
     * Backward-compatible 19-arg constructor for pre-Slice-10 callers and tests.
     */
    public RadarRuleDocument(
            String id,
            String radarId,
            String userId,
            String workspaceId,
            String name,
            List<String> keywords,
            List<String> entities,
            String semanticQuery,
            List<String> channelKeys,
            Long qdrantPointId,
            double minMatchScore,
            boolean enabled,
            String originClusterId,
            Instant lastViewedAt,
            Instant lastMatchedAt,
            RadarDigestSnapshot latestDigest,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion
    ) {
        this(
                id, radarId, userId, workspaceId, name, keywords, entities, semanticQuery, channelKeys,
                qdrantPointId, minMatchScore, enabled, originClusterId, lastViewedAt, lastMatchedAt,
                latestDigest, false, "08:00", null, List.of(), null, null, createdAt, updatedAt, schemaVersion
        );
    }

    /**
     * Backward-compatible 16-arg constructor for pre-Slice-5 callers and tests.
     */
    public RadarRuleDocument(
            String id,
            String radarId,
            String userId,
            String workspaceId,
            String name,
            List<String> keywords,
            List<String> entities,
            String semanticQuery,
            List<String> channelKeys,
            Long qdrantPointId,
            double minMatchScore,
            boolean enabled,
            Instant lastMatchedAt,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion
    ) {
        this(
                id, radarId, userId, workspaceId, name, keywords, entities, semanticQuery, channelKeys,
                qdrantPointId, minMatchScore, enabled, null, null, lastMatchedAt, null,
                createdAt, updatedAt, schemaVersion
        );
    }

    public record RadarDigestSnapshot(
            @Field("digest_id") String digestId,
            @Field("summary") String summary,
            @Field("key_changes") List<DigestKeyChange> keyChanges,
            @Field("citations") List<EventDocument.Citation> citations,
            @Field("covered_event_count") int coveredEventCount,
            @Field("source_event_ids") List<String> sourceEventIds,
            @Field("generated_at") Instant generatedAt
    ) {
        public record DigestKeyChange(
                @Field("fact") String fact,
                @Field("event_id") String eventId,
                @Field("cite_id") String citeId
        ) {
        }
    }
}
