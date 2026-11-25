package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminOverviewResponse(
        @JsonProperty("users_total") long usersTotal,
        @JsonProperty("active_radars_total") long activeRadarsTotal,
        @JsonProperty("deliveries_24h") long deliveries24h,
        @JsonProperty("passed_events_total") long passedEventsTotal,
        @JsonProperty("blocked_clusters_total") long blockedClustersTotal
) {
}
