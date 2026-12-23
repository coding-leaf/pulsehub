package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

/**
 * REST DTOs for custom AI report templates (1:1 {@code snake_case} contract).
 */
public final class ReportTemplateDtos {

    private ReportTemplateDtos() {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReportTemplateItem(
            @JsonProperty("template_id") String templateId,
            @JsonProperty("name") String name,
            @JsonProperty("description") String description,
            @JsonProperty("sections") List<String> sections,
            @JsonProperty("tone_guide") String toneGuide,
            @JsonProperty("default_focus_note") String defaultFocusNote,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReportTemplateListResponse(
            @JsonProperty("items") List<ReportTemplateItem> items
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CreateReportTemplateRequest(
            @JsonProperty("name") String name,
            @JsonProperty("description") String description,
            @JsonProperty("sections") List<String> sections,
            @JsonProperty("tone_guide") String toneGuide,
            @JsonProperty("default_focus_note") String defaultFocusNote
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record UpdateReportTemplateRequest(
            @JsonProperty("name") String name,
            @JsonProperty("description") String description,
            @JsonProperty("sections") List<String> sections,
            @JsonProperty("tone_guide") String toneGuide,
            @JsonProperty("default_focus_note") String defaultFocusNote
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record DeleteReportTemplateResponse(
            @JsonProperty("deleted") boolean deleted,
            @JsonProperty("template_id") String templateId
    ) {
    }
}
