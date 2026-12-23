package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public record RadarUpsertRequest(
        @NotBlank @Size(min = 1, max = 60) String name,
        @JsonProperty("semantic_query") @Size(max = 300) String semanticQuery,
        @Size(max = 20) List<@Size(max = 32) String> keywords,
        @Size(max = 20) List<@Size(max = 32) String> entities,
        @JsonProperty("channel_keys") List<String> channelKeys,
        @JsonProperty("min_match_score") @DecimalMin("0.40") @DecimalMax("0.95") Double minMatchScore,
        Boolean enabled,
        @JsonProperty("notification_channel_ids") @Size(max = 20) List<@Size(max = 64) String> notificationChannelIds,
        @JsonProperty("digest_schedule_enabled") Boolean digestScheduleEnabled,
        @JsonProperty("digest_schedule_time")
        @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d$", message = "digest_schedule_time must be HH:mm")
        String digestScheduleTime,
        @JsonProperty("exclude_keywords") @Size(max = 20) List<@Size(max = 40) String> excludeKeywords,
        @JsonProperty("include_sources") @Size(max = 30) List<@Size(max = 80) String> includeSources,
        @JsonProperty("exclude_sources") @Size(max = 30) List<@Size(max = 80) String> excludeSources,
        @JsonProperty("report_schedule_enabled") Boolean reportScheduleEnabled,
        @JsonProperty("report_schedule_frequency") String reportScheduleFrequency,
        @JsonProperty("report_schedule_time")
        @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d$", message = "report_schedule_time must be HH:mm")
        String reportScheduleTime,
        @JsonProperty("report_schedule_template_type") String reportScheduleTemplateType,
        @JsonProperty("report_schedule_custom_template_id") @Size(max = 64) String reportScheduleCustomTemplateId,
        @JsonProperty("report_schedule_notify_external") Boolean reportScheduleNotifyExternal,
        @JsonProperty("report_schedule_writing_style") String reportScheduleWritingStyle,
        @JsonProperty("report_schedule_length_tier") String reportScheduleLengthTier,
        @JsonProperty("report_schedule_custom_style_note") @Size(max = 200) String reportScheduleCustomStyleNote
) {

    public RadarUpsertRequest(
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> channelKeys,
            Double minMatchScore,
            Boolean enabled,
            List<String> notificationChannelIds,
            Boolean digestScheduleEnabled,
            String digestScheduleTime,
            List<String> excludeKeywords,
            List<String> includeSources,
            List<String> excludeSources,
            Boolean reportScheduleEnabled,
            String reportScheduleFrequency,
            String reportScheduleTime,
            String reportScheduleTemplateType,
            String reportScheduleCustomTemplateId,
            Boolean reportScheduleNotifyExternal
    ) {
        this(name, semanticQuery, keywords, entities, channelKeys, minMatchScore, enabled,
                notificationChannelIds, digestScheduleEnabled, digestScheduleTime,
                excludeKeywords, includeSources, excludeSources,
                reportScheduleEnabled, reportScheduleFrequency, reportScheduleTime,
                reportScheduleTemplateType, reportScheduleCustomTemplateId, reportScheduleNotifyExternal,
                null, null, null);
    }

    public RadarUpsertRequest(
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> channelKeys,
            Double minMatchScore,
            Boolean enabled,
            List<String> notificationChannelIds,
            Boolean digestScheduleEnabled,
            String digestScheduleTime,
            List<String> excludeKeywords,
            List<String> includeSources,
            List<String> excludeSources
    ) {
        this(name, semanticQuery, keywords, entities, channelKeys, minMatchScore, enabled,
                notificationChannelIds, digestScheduleEnabled, digestScheduleTime,
                excludeKeywords, includeSources, excludeSources,
                null, null, null, null, null, null);
    }

    public RadarUpsertRequest(
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> channelKeys,
            Double minMatchScore,
            Boolean enabled,
            List<String> notificationChannelIds,
            Boolean digestScheduleEnabled,
            String digestScheduleTime
    ) {
        this(name, semanticQuery, keywords, entities, channelKeys, minMatchScore, enabled,
                notificationChannelIds, digestScheduleEnabled, digestScheduleTime, null, null, null);
    }

    public RadarUpsertRequest(
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> channelKeys,
            Double minMatchScore,
            Boolean enabled,
            Boolean digestScheduleEnabled,
            String digestScheduleTime
    ) {
        this(name, semanticQuery, keywords, entities, channelKeys, minMatchScore, enabled, null,
                digestScheduleEnabled, digestScheduleTime, null, null, null);
    }

    public RadarUpsertRequest(
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> channelKeys,
            Double minMatchScore,
            Boolean enabled
    ) {
        this(name, semanticQuery, keywords, entities, channelKeys, minMatchScore, enabled,
                null, null, null, null, null, null);
    }
}
