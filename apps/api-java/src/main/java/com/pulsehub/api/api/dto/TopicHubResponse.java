package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record TopicHubResponse(
        String topic,
        boolean blocked,
        @JsonProperty("total_events") long totalEvents,
        List<ChannelCount> channels,
        @JsonProperty("daily_trend") List<DailyTrendPoint> dailyTrend,
        List<EventListItemResponse> items
) {

    public record ChannelCount(
            @JsonProperty("channel_key") String channelKey,
            long count
    ) {
    }

    public record DailyTrendPoint(
            String date,
            long count,
            @JsonProperty("avg_heat") double avgHeat
    ) {
    }
}
