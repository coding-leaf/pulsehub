package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record NotificationChannelResponse(
        @JsonProperty("channel_config_id") String channelConfigId,
        @JsonProperty("channel_type") String channelType,
        @JsonProperty("label") String label,
        @JsonProperty("target_masked") String targetMasked,
        @JsonProperty("enabled") boolean enabled,
        @JsonProperty("verified") boolean verified,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("push_mode") String pushMode,
        @JsonProperty("digest_frequency") String digestFrequency,
        @JsonProperty("digest_time") String digestTime,
        @JsonProperty("daily_push_limit") Integer dailyPushLimit,
        @JsonProperty("quiet_hours_enabled") boolean quietHoursEnabled,
        @JsonProperty("quiet_start") String quietStart,
        @JsonProperty("quiet_end") String quietEnd
) {
    /**
     * Backward-compatible 7-arg constructor for pre-policy callers and tests.
     */
    public NotificationChannelResponse(
            String channelConfigId,
            String channelType,
            String label,
            String targetMasked,
            boolean enabled,
            boolean verified,
            Instant createdAt
    ) {
        this(
                channelConfigId,
                channelType,
                label,
                targetMasked,
                enabled,
                verified,
                createdAt,
                "email".equals(channelType) ? "digest_only" : "realtime",
                "daily",
                "08:30",
                null,
                false,
                "22:00",
                "08:00"
        );
    }
}
