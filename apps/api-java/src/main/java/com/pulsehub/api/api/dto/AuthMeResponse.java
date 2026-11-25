package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AuthMeResponse(
        @JsonProperty("user") UserProfileResponse user,
        @JsonProperty("quotas") List<QuotaItemResponse> quotas,
        @JsonProperty("unread_count") long unreadCount,
        @JsonProperty("radar_count") long radarCount,
        @JsonProperty("radar_limit") int radarLimit,
        @JsonProperty("rss_url") String rssUrl
) {
}
