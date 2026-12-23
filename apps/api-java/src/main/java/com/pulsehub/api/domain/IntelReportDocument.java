package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Archived AI intelligence report aligned with contracts/mongodb-schema.md (v0.12).
 */
@Document(collection = "intel_reports")
public record IntelReportDocument(
        @Id String id,
        @Indexed(unique = true) @Field("report_id") String reportId,
        @Field("user_id") String userId,
        @Field("workspace_id") String workspaceId,
        @Field("title") String title,
        @Field("template_type") String templateType,
        @Field("source_mode") String sourceMode,
        @Field("source_radar_id") String sourceRadarId,
        @Field("source_event_ids") List<String> sourceEventIds,
        @Field("focus_note") String focusNote,
        @Field("executive_summary") String executiveSummary,
        @Field("sections") List<ReportSection> sections,
        @Field("key_takeaways") List<ReportBulletPoint> keyTakeaways,
        @Field("citations") List<ReportCitation> citations,
        @Field("user_notes") String userNotes,
        @Field("model") String model,
        @Field("prompt_tokens") int promptTokens,
        @Field("completion_tokens") int completionTokens,
        @Field("total_tokens") int totalTokens,
        @Field("cost_usd") double costUsd,
        @Field("cost_cny") double costCny,
        @Field("created_at") Instant createdAt,
        @Field("updated_at") Instant updatedAt,
        @Field("schema_version") String schemaVersion,
        @Field("status") String status,
        @Field("error_code") String errorCode,
        @Field("error_message") String errorMessage,
        @Field("radar_name") String radarName,
        @Field("quota_day") String quotaDay,
        @Field("quota_refunded") boolean quotaRefunded,
        @Field("custom_template_id") String customTemplateId,
        @Field("template_name") String templateName,
        @Field("custom_sections") List<String> customSections,
        @Field("custom_tone") String customTone,
        @Field("trigger_type") String triggerType,
        @Field("notify_external_on_complete") boolean notifyExternalOnComplete,
        @Field("external_notified_at") Instant externalNotifiedAt,
        @Field("generation_id") String generationId,
        @Field("lease_expires_at") Instant leaseExpiresAt,
        @Field("writing_style") String writingStyle,
        @Field("length_tier") String lengthTier,
        @Field("custom_style_note") String customStyleNote
) {

    public static final String COLLECTION = "intel_reports";
    public static final String CURRENT_SCHEMA_VERSION = "1.0";
    public static final String STATUS_QUEUED = "queued";
    public static final String STATUS_GENERATING = "generating";
    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_FAILED = "failed";
    public static final String TRIGGER_MANUAL = "manual";
    public static final String TRIGGER_SCHEDULED = "scheduled";
    public static final String DEFAULT_LENGTH_TIER = "standard";

    @PersistenceCreator
    public IntelReportDocument {
    }

    /**
     * Backward-compatible 39-arg constructor for pre-personalization callers and tests.
     */
    public IntelReportDocument(
            String id,
            String reportId,
            String userId,
            String workspaceId,
            String title,
            String templateType,
            String sourceMode,
            String sourceRadarId,
            List<String> sourceEventIds,
            String focusNote,
            String executiveSummary,
            List<ReportSection> sections,
            List<ReportBulletPoint> keyTakeaways,
            List<ReportCitation> citations,
            String userNotes,
            String model,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            double costUsd,
            double costCny,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion,
            String status,
            String errorCode,
            String errorMessage,
            String radarName,
            String quotaDay,
            boolean quotaRefunded,
            String customTemplateId,
            String templateName,
            List<String> customSections,
            String customTone,
            String triggerType,
            boolean notifyExternalOnComplete,
            Instant externalNotifiedAt,
            String generationId,
            Instant leaseExpiresAt
    ) {
        this(
                id,
                reportId,
                userId,
                workspaceId,
                title,
                templateType,
                sourceMode,
                sourceRadarId,
                sourceEventIds,
                focusNote,
                executiveSummary,
                sections,
                keyTakeaways,
                citations,
                userNotes,
                model,
                promptTokens,
                completionTokens,
                totalTokens,
                costUsd,
                costCny,
                createdAt,
                updatedAt,
                schemaVersion,
                status,
                errorCode,
                errorMessage,
                radarName,
                quotaDay,
                quotaRefunded,
                customTemplateId,
                templateName,
                customSections,
                customTone,
                triggerType,
                notifyExternalOnComplete,
                externalNotifiedAt,
                generationId,
                leaseExpiresAt,
                null,
                null,
                null
        );
    }

    /**
     * Backward-compatible 37-arg constructor for pre-generation_id callers and tests.
     */
    public IntelReportDocument(
            String id,
            String reportId,
            String userId,
            String workspaceId,
            String title,
            String templateType,
            String sourceMode,
            String sourceRadarId,
            List<String> sourceEventIds,
            String focusNote,
            String executiveSummary,
            List<ReportSection> sections,
            List<ReportBulletPoint> keyTakeaways,
            List<ReportCitation> citations,
            String userNotes,
            String model,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            double costUsd,
            double costCny,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion,
            String status,
            String errorCode,
            String errorMessage,
            String radarName,
            String quotaDay,
            boolean quotaRefunded,
            String customTemplateId,
            String templateName,
            List<String> customSections,
            String customTone,
            String triggerType,
            boolean notifyExternalOnComplete,
            Instant externalNotifiedAt
    ) {
        this(
                id,
                reportId,
                userId,
                workspaceId,
                title,
                templateType,
                sourceMode,
                sourceRadarId,
                sourceEventIds,
                focusNote,
                executiveSummary,
                sections,
                keyTakeaways,
                citations,
                userNotes,
                model,
                promptTokens,
                completionTokens,
                totalTokens,
                costUsd,
                costCny,
                createdAt,
                updatedAt,
                schemaVersion,
                status,
                errorCode,
                errorMessage,
                radarName,
                quotaDay,
                quotaRefunded,
                customTemplateId,
                templateName,
                customSections,
                customTone,
                triggerType,
                notifyExternalOnComplete,
                externalNotifiedAt,
                null,
                null
        );
    }

    /**
     * Backward-compatible 30-arg constructor for pre-custom-template callers and tests.
     */
    public IntelReportDocument(
            String id,
            String reportId,
            String userId,
            String workspaceId,
            String title,
            String templateType,
            String sourceMode,
            String sourceRadarId,
            List<String> sourceEventIds,
            String focusNote,
            String executiveSummary,
            List<ReportSection> sections,
            List<ReportBulletPoint> keyTakeaways,
            List<ReportCitation> citations,
            String userNotes,
            String model,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            double costUsd,
            double costCny,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion,
            String status,
            String errorCode,
            String errorMessage,
            String radarName,
            String quotaDay,
            boolean quotaRefunded
    ) {
        this(
                id,
                reportId,
                userId,
                workspaceId,
                title,
                templateType,
                sourceMode,
                sourceRadarId,
                sourceEventIds,
                focusNote,
                executiveSummary,
                sections,
                keyTakeaways,
                citations,
                userNotes,
                model,
                promptTokens,
                completionTokens,
                totalTokens,
                costUsd,
                costCny,
                createdAt,
                updatedAt,
                schemaVersion,
                status,
                errorCode,
                errorMessage,
                radarName,
                quotaDay,
                quotaRefunded,
                null,
                null,
                List.of(),
                null,
                TRIGGER_MANUAL,
                false,
                null
        );
    }

    /**
     * Backward-compatible constructor for legacy documents and existing callers/tests.
     */
    public IntelReportDocument(
            String id,
            String reportId,
            String userId,
            String workspaceId,
            String title,
            String templateType,
            String sourceMode,
            String sourceRadarId,
            List<String> sourceEventIds,
            String focusNote,
            String executiveSummary,
            List<ReportSection> sections,
            List<ReportBulletPoint> keyTakeaways,
            List<ReportCitation> citations,
            String userNotes,
            String model,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            double costUsd,
            double costCny,
            Instant createdAt,
            Instant updatedAt,
            String schemaVersion
    ) {
        this(
                id,
                reportId,
                userId,
                workspaceId,
                title,
                templateType,
                sourceMode,
                sourceRadarId,
                sourceEventIds,
                focusNote,
                executiveSummary,
                sections,
                keyTakeaways,
                citations,
                userNotes,
                model,
                promptTokens,
                completionTokens,
                totalTokens,
                costUsd,
                costCny,
                createdAt,
                updatedAt,
                schemaVersion,
                STATUS_COMPLETED,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                List.of(),
                null,
                TRIGGER_MANUAL,
                false,
                null
        );
    }

    public String effectiveStatus() {
        return (status == null || status.isBlank()) ? STATUS_COMPLETED : status.trim();
    }

    public String effectiveTriggerType() {
        return (triggerType == null || triggerType.isBlank()) ? TRIGGER_MANUAL : triggerType.trim();
    }

    public String effectiveLengthTier() {
        return (lengthTier == null || lengthTier.isBlank()) ? DEFAULT_LENGTH_TIER : lengthTier.trim();
    }

    public IntelReportDocument withEdits(String nextTitle, String nextUserNotes, Instant nextUpdatedAt) {
        return new IntelReportDocument(
                id,
                reportId,
                userId,
                workspaceId,
                nextTitle,
                templateType,
                sourceMode,
                sourceRadarId,
                sourceEventIds,
                focusNote,
                executiveSummary,
                sections,
                keyTakeaways,
                citations,
                nextUserNotes,
                model,
                promptTokens,
                completionTokens,
                totalTokens,
                costUsd,
                costCny,
                createdAt,
                nextUpdatedAt,
                schemaVersion,
                status,
                errorCode,
                errorMessage,
                radarName,
                quotaDay,
                quotaRefunded,
                customTemplateId,
                templateName,
                customSections,
                customTone,
                triggerType,
                notifyExternalOnComplete,
                externalNotifiedAt,
                generationId,
                leaseExpiresAt,
                writingStyle,
                lengthTier,
                customStyleNote
        );
    }

    public record ReportBulletPoint(
            @Field("text") String text,
            @Field("cite_id") String citeId,
            @Field("event_id") String eventId
    ) {
    }

    public record ReportSection(
            @Field("heading") String heading,
            @Field("content") String content,
            @Field("bullet_points") List<ReportBulletPoint> bulletPoints
    ) {
    }

    public record ReportCitation(
            @Field("cite_id") String citeId,
            @Field("article_id") String articleId,
            @Field("event_id") String eventId,
            @Field("url") String url,
            @Field("source_name") String sourceName,
            @Field("title") String title,
            @Field("verbatim_quote") String verbatimQuote
    ) {
    }
}
