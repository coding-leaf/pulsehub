package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

public record NotificationChannelPatchRequest(
        @Size(max = 50) String label,
        @Size(min = 3, max = 512) String target,
        Boolean enabled,
        @JsonProperty("push_mode") String pushMode,
        @JsonProperty("digest_frequency") String digestFrequency,
        @JsonProperty("digest_time") String digestTime,
        @JsonProperty("daily_push_limit") @Min(1) @Max(200) Integer dailyPushLimit,
        @JsonProperty("clear_daily_push_limit") Boolean clearDailyPushLimit,
        @JsonProperty("quiet_hours_enabled") Boolean quietHoursEnabled,
        @JsonProperty("quiet_start") String quietStart,
        @JsonProperty("quiet_end") String quietEnd
) {
    /**
     * Backward-compatible 3-arg constructor for pre-policy callers and tests.
     */
    public NotificationChannelPatchRequest(
            String label,
            String target,
            Boolean enabled
    ) {
        this(label, target, enabled, null, null, null, null, null, null, null, null);
    }
}
