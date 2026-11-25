package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RadarWorkspaceResponse(
        @JsonProperty("radar") RadarResponse radar,
        @JsonProperty("origin_event") RadarOriginEventDto originEvent,
        @JsonProperty("latest_digest") RadarDigestResponse latestDigest,
        @JsonProperty("unread_count") int unreadCount,
        @JsonProperty("total_matched_count") int totalMatchedCount,
        @JsonProperty("activity_7d") List<RadarActivityPointDto> activity7d,
        @JsonProperty("items") List<RadarFeedItemDto> items
) {
}
