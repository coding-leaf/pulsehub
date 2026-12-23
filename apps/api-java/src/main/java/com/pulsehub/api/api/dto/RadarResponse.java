package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RadarResponse(
        @JsonProperty("radar_id") String radarId,
        @JsonProperty("name") String name,
        @JsonProperty("semantic_query") String semanticQuery,
        @JsonProperty("keywords") List<String> keywords,
        @JsonProperty("entities") List<String> entities,
        @JsonProperty("exclude_keywords") List<String> excludeKeywords,
        @JsonProperty("include_sources") List<String> includeSources,
        @JsonProperty("exclude_sources") List<String> excludeSources,
        @JsonProperty("channel_keys") List<String> channelKeys,
        @JsonProperty("min_match_score") double minMatchScore,
        @JsonProperty("enabled") boolean enabled,
        @JsonProperty("origin_cluster_id") String originClusterId,
        @JsonProperty("last_viewed_at") Instant lastViewedAt,
        @JsonProperty("last_matched_at") Instant lastMatchedAt,
        @JsonProperty("unread_count") int unreadCount,
        @JsonProperty("total_matched_count") int totalMatchedCount,
        @JsonProperty("latest_digest_summary") String latestDigestSummary,
        @JsonProperty("latest_digest_at") Instant latestDigestAt,
        @JsonProperty("notification_channel_ids") List<String> notificationChannelIds,
        @JsonProperty("sync_status") String syncStatus,
        @JsonProperty("last_synced_at") Instant lastSyncedAt,
        @JsonProperty("digest_schedule_enabled") boolean digestScheduleEnabled,
        @JsonProperty("digest_schedule_time") String digestScheduleTime,
        @JsonProperty("last_scheduled_digest_day") String lastScheduledDigestDay,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("updated_at") Instant updatedAt,
        @JsonProperty("report_schedule_enabled") boolean reportScheduleEnabled,
        @JsonProperty("report_schedule_frequency") String reportScheduleFrequency,
        @JsonProperty("report_schedule_time") String reportScheduleTime,
        @JsonProperty("report_schedule_template_type") String reportScheduleTemplateType,
        @JsonProperty("report_schedule_custom_template_id") String reportScheduleCustomTemplateId,
        @JsonProperty("report_schedule_notify_external") boolean reportScheduleNotifyExternal,
        @JsonProperty("last_scheduled_report_day") String lastScheduledReportDay,
        @JsonProperty("report_schedule_writing_style") String reportScheduleWritingStyle,
        @JsonProperty("report_schedule_length_tier") String reportScheduleLengthTier,
        @JsonProperty("report_schedule_custom_style_note") String reportScheduleCustomStyleNote
) {

    /**
     * Backward-compatible 33-arg constructor for pre-report-personalization callers and tests.
     */
    public RadarResponse(
            String radarId,
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> excludeKeywords,
            List<String> includeSources,
            List<String> excludeSources,
            List<String> channelKeys,
            double minMatchScore,
            boolean enabled,
            String originClusterId,
            Instant lastViewedAt,
            Instant lastMatchedAt,
            int unreadCount,
            int totalMatchedCount,
            String latestDigestSummary,
            Instant latestDigestAt,
            List<String> notificationChannelIds,
            String syncStatus,
            Instant lastSyncedAt,
            boolean digestScheduleEnabled,
            String digestScheduleTime,
            String lastScheduledDigestDay,
            Instant createdAt,
            Instant updatedAt,
            boolean reportScheduleEnabled,
            String reportScheduleFrequency,
            String reportScheduleTime,
            String reportScheduleTemplateType,
            String reportScheduleCustomTemplateId,
            boolean reportScheduleNotifyExternal,
            String lastScheduledReportDay
    ) {
        this(
                radarId, name, semanticQuery, keywords, entities,
                excludeKeywords, includeSources, excludeSources,
                channelKeys, minMatchScore, enabled, originClusterId, lastViewedAt, lastMatchedAt,
                unreadCount, totalMatchedCount, latestDigestSummary, latestDigestAt,
                notificationChannelIds, syncStatus, lastSyncedAt, digestScheduleEnabled,
                digestScheduleTime, lastScheduledDigestDay, createdAt, updatedAt,
                reportScheduleEnabled, reportScheduleFrequency, reportScheduleTime,
                reportScheduleTemplateType, reportScheduleCustomTemplateId,
                reportScheduleNotifyExternal, lastScheduledReportDay,
                null, "standard", null
        );
    }

    /**
     * Backward-compatible 26-arg constructor for pre-report-schedule callers and tests.
     */
    public RadarResponse(
            String radarId,
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> excludeKeywords,
            List<String> includeSources,
            List<String> excludeSources,
            List<String> channelKeys,
            double minMatchScore,
            boolean enabled,
            String originClusterId,
            Instant lastViewedAt,
            Instant lastMatchedAt,
            int unreadCount,
            int totalMatchedCount,
            String latestDigestSummary,
            Instant latestDigestAt,
            List<String> notificationChannelIds,
            String syncStatus,
            Instant lastSyncedAt,
            boolean digestScheduleEnabled,
            String digestScheduleTime,
            String lastScheduledDigestDay,
            Instant createdAt,
            Instant updatedAt
    ) {
        this(
                radarId, name, semanticQuery, keywords, entities,
                excludeKeywords, includeSources, excludeSources,
                channelKeys, minMatchScore, enabled, originClusterId, lastViewedAt, lastMatchedAt,
                unreadCount, totalMatchedCount, latestDigestSummary, latestDigestAt,
                notificationChannelIds, syncStatus, lastSyncedAt, digestScheduleEnabled,
                digestScheduleTime, lastScheduledDigestDay, createdAt, updatedAt,
                false, "weekly_monday", "09:00", "weekly_brief", null, false, null
        );
    }

    /**
     * Backward-compatible 23-arg constructor for pre-noise-filter callers and tests.
     */
    public RadarResponse(
            String radarId,
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> channelKeys,
            double minMatchScore,
            boolean enabled,
            String originClusterId,
            Instant lastViewedAt,
            Instant lastMatchedAt,
            int unreadCount,
            int totalMatchedCount,
            String latestDigestSummary,
            Instant latestDigestAt,
            List<String> notificationChannelIds,
            String syncStatus,
            Instant lastSyncedAt,
            boolean digestScheduleEnabled,
            String digestScheduleTime,
            String lastScheduledDigestDay,
            Instant createdAt,
            Instant updatedAt
    ) {
        this(
                radarId, name, semanticQuery, keywords, entities,
                List.of(), List.of(), List.of(),
                channelKeys, minMatchScore, enabled, originClusterId, lastViewedAt, lastMatchedAt,
                unreadCount, totalMatchedCount, latestDigestSummary, latestDigestAt,
                notificationChannelIds, syncStatus, lastSyncedAt, digestScheduleEnabled,
                digestScheduleTime, lastScheduledDigestDay, createdAt, updatedAt
        );
    }

    /**
     * Backward-compatible 20-arg constructor for pre-Slice-2 callers and tests.
     */
    public RadarResponse(
            String radarId,
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> channelKeys,
            double minMatchScore,
            boolean enabled,
            String originClusterId,
            Instant lastViewedAt,
            Instant lastMatchedAt,
            int unreadCount,
            int totalMatchedCount,
            String latestDigestSummary,
            Instant latestDigestAt,
            boolean digestScheduleEnabled,
            String digestScheduleTime,
            String lastScheduledDigestDay,
            Instant createdAt,
            Instant updatedAt
    ) {
        this(
                radarId, name, semanticQuery, keywords, entities, channelKeys,
                minMatchScore, enabled, originClusterId, lastViewedAt, lastMatchedAt,
                unreadCount, totalMatchedCount, latestDigestSummary, latestDigestAt,
                List.of(), "pending", null, digestScheduleEnabled, digestScheduleTime,
                lastScheduledDigestDay, createdAt, updatedAt
        );
    }

    /**
     * Backward-compatible 17-arg constructor for pre-Slice-10 callers and tests.
     */
    public RadarResponse(
            String radarId,
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> channelKeys,
            double minMatchScore,
            boolean enabled,
            String originClusterId,
            Instant lastViewedAt,
            Instant lastMatchedAt,
            int unreadCount,
            int totalMatchedCount,
            String latestDigestSummary,
            Instant latestDigestAt,
            Instant createdAt,
            Instant updatedAt
    ) {
        this(
                radarId, name, semanticQuery, keywords, entities, channelKeys,
                minMatchScore, enabled, originClusterId, lastViewedAt, lastMatchedAt,
                unreadCount, totalMatchedCount, latestDigestSummary, latestDigestAt,
                List.of(), "pending", null, false, "08:00", null, createdAt, updatedAt
        );
    }

    /**
     * Backward-compatible 11-arg constructor for pre-Slice-5 callers and tests.
     */
    public RadarResponse(
            String radarId,
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> channelKeys,
            double minMatchScore,
            boolean enabled,
            Instant lastMatchedAt,
            Instant createdAt,
            Instant updatedAt
    ) {
        this(
                radarId, name, semanticQuery, keywords, entities, channelKeys,
                minMatchScore, enabled, null, null, lastMatchedAt, 0, 0,
                null, null, createdAt, updatedAt
        );
    }
}
