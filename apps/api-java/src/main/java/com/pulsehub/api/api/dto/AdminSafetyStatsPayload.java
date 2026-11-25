package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

/**
 * Strictly sanitized Stage-1/Stage-2 safety gate aggregate statistics.
 * Never carries raw cluster titles, article bodies, or URLs.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminSafetyStatsPayload(
        @JsonProperty("days") int days,
        @JsonProperty("total_passed") long totalPassed,
        @JsonProperty("total_blocked") long totalBlocked,
        @JsonProperty("total_pending") long totalPending,
        @JsonProperty("reason_counts") List<ReasonCount> reasonCounts,
        @JsonProperty("daily_series") List<DailyBucket> dailySeries
) {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ReasonCount(
            @JsonProperty("reason") String reason,
            @JsonProperty("count") long count
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record DailyBucket(
            @JsonProperty("day") String day,
            @JsonProperty("passed") long passed,
            @JsonProperty("blocked") long blocked
    ) {
    }
}
