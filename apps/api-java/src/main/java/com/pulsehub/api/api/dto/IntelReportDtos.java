package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

/**
 * REST DTOs for AI intelligence reports and public share links (1:1 {@code snake_case} contract).
 */
public final class IntelReportDtos {

    private IntelReportDtos() {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReportBulletPointDto(
            @JsonProperty("text") String text,
            @JsonProperty("cite_id") String citeId,
            @JsonProperty("event_id") String eventId
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReportSectionDto(
            @JsonProperty("heading") String heading,
            @JsonProperty("content") String content,
            @JsonProperty("bullet_points") List<ReportBulletPointDto> bulletPoints
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReportCitationDto(
            @JsonProperty("cite_id") String citeId,
            @JsonProperty("article_id") String articleId,
            @JsonProperty("event_id") String eventId,
            @JsonProperty("url") String url,
            @JsonProperty("source_name") String sourceName,
            @JsonProperty("title") String title,
            @JsonProperty("verbatim_quote") String verbatimQuote
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReportSummaryItem(
            @JsonProperty("report_id") String reportId,
            @JsonProperty("title") String title,
            @JsonProperty("template_type") String templateType,
            @JsonProperty("source_mode") String sourceMode,
            @JsonProperty("source_radar_id") String sourceRadarId,
            @JsonProperty("source_event_count") int sourceEventCount,
            @JsonProperty("executive_summary") String executiveSummary,
            @JsonProperty("model") String model,
            @JsonProperty("total_tokens") int totalTokens,
            @JsonProperty("cost_usd") double costUsd,
            @JsonProperty("cost_cny") double costCny,
            @JsonProperty("active_share_count") long activeShareCount,
            @JsonProperty("status") String status,
            @JsonProperty("error_code") String errorCode,
            @JsonProperty("error_message") String errorMessage,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("custom_template_id") String customTemplateId,
            @JsonProperty("template_name") String templateName,
            @JsonProperty("trigger_type") String triggerType,
            @JsonProperty("writing_style") String writingStyle,
            @JsonProperty("length_tier") String lengthTier
    ) {
        public ReportSummaryItem(
                String reportId,
                String title,
                String templateType,
                String sourceMode,
                String sourceRadarId,
                int sourceEventCount,
                String executiveSummary,
                String model,
                int totalTokens,
                double costUsd,
                double costCny,
                long activeShareCount,
                String status,
                String errorCode,
                String errorMessage,
                Instant createdAt,
                Instant updatedAt,
                String customTemplateId,
                String templateName,
                String triggerType
        ) {
            this(
                    reportId, title, templateType, sourceMode, sourceRadarId, sourceEventCount,
                    executiveSummary, model, totalTokens, costUsd, costCny, activeShareCount,
                    status, errorCode, errorMessage, createdAt, updatedAt,
                    customTemplateId, templateName, triggerType, null, "standard"
            );
        }

        public ReportSummaryItem(
                String reportId,
                String title,
                String templateType,
                String sourceMode,
                String sourceRadarId,
                int sourceEventCount,
                String executiveSummary,
                String model,
                int totalTokens,
                double costUsd,
                double costCny,
                long activeShareCount,
                String status,
                String errorCode,
                String errorMessage,
                Instant createdAt,
                Instant updatedAt
        ) {
            this(
                    reportId, title, templateType, sourceMode, sourceRadarId, sourceEventCount,
                    executiveSummary, model, totalTokens, costUsd, costCny, activeShareCount,
                    status, errorCode, errorMessage, createdAt, updatedAt,
                    null, null, "manual"
            );
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReportListResponse(
            @JsonProperty("items") List<ReportSummaryItem> items,
            @JsonProperty("page") int page,
            @JsonProperty("size") int size,
            @JsonProperty("total") long total
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record GenerateReportRequest(
            @JsonProperty("template_type") String templateType,
            @JsonProperty("source_mode") String sourceMode,
            @JsonProperty("event_ids") List<String> eventIds,
            @JsonProperty("radar_id") String radarId,
            @JsonProperty("focus_note") String focusNote,
            @JsonProperty("custom_template_id") String customTemplateId,
            @JsonProperty("writing_style") String writingStyle,
            @JsonProperty("length_tier") String lengthTier,
            @JsonProperty("custom_style_note") String customStyleNote
    ) {
        public GenerateReportRequest(
                String templateType,
                String sourceMode,
                List<String> eventIds,
                String radarId,
                String focusNote,
                String customTemplateId
        ) {
            this(templateType, sourceMode, eventIds, radarId, focusNote, customTemplateId, null, null, null);
        }

        public GenerateReportRequest(
                String templateType,
                String sourceMode,
                List<String> eventIds,
                String radarId,
                String focusNote
        ) {
            this(templateType, sourceMode, eventIds, radarId, focusNote, null);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record UpdateReportRequest(
            @JsonProperty("title") String title,
            @JsonProperty("user_notes") String userNotes
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReportDetailResponse(
            @JsonProperty("report_id") String reportId,
            @JsonProperty("title") String title,
            @JsonProperty("template_type") String templateType,
            @JsonProperty("source_mode") String sourceMode,
            @JsonProperty("source_radar_id") String sourceRadarId,
            @JsonProperty("source_event_ids") List<String> sourceEventIds,
            @JsonProperty("focus_note") String focusNote,
            @JsonProperty("executive_summary") String executiveSummary,
            @JsonProperty("sections") List<ReportSectionDto> sections,
            @JsonProperty("key_takeaways") List<ReportBulletPointDto> keyTakeaways,
            @JsonProperty("citations") List<ReportCitationDto> citations,
            @JsonProperty("user_notes") String userNotes,
            @JsonProperty("model") String model,
            @JsonProperty("prompt_tokens") int promptTokens,
            @JsonProperty("completion_tokens") int completionTokens,
            @JsonProperty("total_tokens") int totalTokens,
            @JsonProperty("cost_usd") double costUsd,
            @JsonProperty("cost_cny") double costCny,
            @JsonProperty("redacted_event_count") int redactedEventCount,
            @JsonProperty("redacted_notice") String redactedNotice,
            @JsonProperty("status") String status,
            @JsonProperty("error_code") String errorCode,
            @JsonProperty("error_message") String errorMessage,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("custom_template_id") String customTemplateId,
            @JsonProperty("template_name") String templateName,
            @JsonProperty("trigger_type") String triggerType,
            @JsonProperty("writing_style") String writingStyle,
            @JsonProperty("length_tier") String lengthTier,
            @JsonProperty("custom_style_note") String customStyleNote
    ) {
        public ReportDetailResponse(
                String reportId,
                String title,
                String templateType,
                String sourceMode,
                String sourceRadarId,
                List<String> sourceEventIds,
                String focusNote,
                String executiveSummary,
                List<ReportSectionDto> sections,
                List<ReportBulletPointDto> keyTakeaways,
                List<ReportCitationDto> citations,
                String userNotes,
                String model,
                int promptTokens,
                int completionTokens,
                int totalTokens,
                double costUsd,
                double costCny,
                int redactedEventCount,
                String redactedNotice,
                String status,
                String errorCode,
                String errorMessage,
                Instant createdAt,
                Instant updatedAt,
                String customTemplateId,
                String templateName,
                String triggerType
        ) {
            this(
                    reportId, title, templateType, sourceMode, sourceRadarId, sourceEventIds,
                    focusNote, executiveSummary, sections, keyTakeaways, citations, userNotes,
                    model, promptTokens, completionTokens, totalTokens, costUsd, costCny,
                    redactedEventCount, redactedNotice, status, errorCode, errorMessage,
                    createdAt, updatedAt, customTemplateId, templateName, triggerType,
                    null, "standard", null
            );
        }

        public ReportDetailResponse(
                String reportId,
                String title,
                String templateType,
                String sourceMode,
                String sourceRadarId,
                List<String> sourceEventIds,
                String focusNote,
                String executiveSummary,
                List<ReportSectionDto> sections,
                List<ReportBulletPointDto> keyTakeaways,
                List<ReportCitationDto> citations,
                String userNotes,
                String model,
                int promptTokens,
                int completionTokens,
                int totalTokens,
                double costUsd,
                double costCny,
                int redactedEventCount,
                String redactedNotice,
                String status,
                String errorCode,
                String errorMessage,
                Instant createdAt,
                Instant updatedAt
        ) {
            this(
                    reportId, title, templateType, sourceMode, sourceRadarId, sourceEventIds,
                    focusNote, executiveSummary, sections, keyTakeaways, citations, userNotes,
                    model, promptTokens, completionTokens, totalTokens, costUsd, costCny,
                    redactedEventCount, redactedNotice, status, errorCode, errorMessage,
                    createdAt, updatedAt, null, null, "manual"
            );
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record DeleteReportResponse(
            @JsonProperty("deleted") boolean deleted,
            @JsonProperty("report_id") String reportId
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReportShareItem(
            @JsonProperty("share_id") String shareId,
            @JsonProperty("report_id") String reportId,
            @JsonProperty("token_prefix") String tokenPrefix,
            @JsonProperty("passcode_required") boolean passcodeRequired,
            @JsonProperty("status") String status,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("view_count") long viewCount,
            @JsonProperty("last_viewed_at") Instant lastViewedAt,
            @JsonProperty("revoked_at") Instant revokedAt,
            @JsonProperty("created_at") Instant createdAt
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReportShareListResponse(
            @JsonProperty("items") List<ReportShareItem> items
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateReportShareRequest(
            @JsonProperty("expires_in_days") Integer expiresInDays,
            @JsonProperty("passcode") String passcode
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateReportShareResponse(
            @JsonProperty("share_token") String shareToken,
            @JsonProperty("share_path") String sharePath,
            @JsonProperty("item") ReportShareItem item
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record PublicSharedReportDto(
            @JsonProperty("title") String title,
            @JsonProperty("template_type") String templateType,
            @JsonProperty("executive_summary") String executiveSummary,
            @JsonProperty("sections") List<ReportSectionDto> sections,
            @JsonProperty("key_takeaways") List<ReportBulletPointDto> keyTakeaways,
            @JsonProperty("citations") List<ReportCitationDto> citations,
            @JsonProperty("source_event_count") int sourceEventCount,
            @JsonProperty("redacted_event_count") int redactedEventCount,
            @JsonProperty("redacted_notice") String redactedNotice,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt,
            @JsonProperty("custom_template_id") String customTemplateId,
            @JsonProperty("template_name") String templateName
    ) {
        public PublicSharedReportDto(
                String title,
                String templateType,
                String executiveSummary,
                List<ReportSectionDto> sections,
                List<ReportBulletPointDto> keyTakeaways,
                List<ReportCitationDto> citations,
                int sourceEventCount,
                int redactedEventCount,
                String redactedNotice,
                Instant createdAt,
                Instant updatedAt
        ) {
            this(
                    title, templateType, executiveSummary, sections, keyTakeaways, citations,
                    sourceEventCount, redactedEventCount, redactedNotice, createdAt, updatedAt,
                    null, null
            );
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record PublicShareResponse(
            @JsonProperty("locked") boolean locked,
            @JsonProperty("passcode_required") boolean passcodeRequired,
            @JsonProperty("title") String title,
            @JsonProperty("expires_at") Instant expiresAt,
            @JsonProperty("shared_at") Instant sharedAt,
            @JsonProperty("view_count") Long viewCount,
            @JsonProperty("report") PublicSharedReportDto report
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record UnlockShareRequest(
            @JsonProperty("passcode") String passcode
    ) {
    }
}
