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
        @Field("schema_version") String schemaVersion
) {

    public static final String COLLECTION = "intel_reports";
    public static final String CURRENT_SCHEMA_VERSION = "1.0";

    @PersistenceCreator
    public IntelReportDocument {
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
                schemaVersion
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
