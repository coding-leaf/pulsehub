package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record RadarTemplateDto(
        @JsonProperty("template_id") String templateId,
        String name,
        String description,
        String category,
        @JsonProperty("semantic_query") String semanticQuery,
        List<String> keywords,
        List<String> entities,
        @JsonProperty("channel_keys") List<String> channelKeys,
        @JsonProperty("min_match_score") double minMatchScore,
        @JsonProperty("digest_schedule_enabled") boolean digestScheduleEnabled,
        @JsonProperty("digest_schedule_time") String digestScheduleTime
) {
}
