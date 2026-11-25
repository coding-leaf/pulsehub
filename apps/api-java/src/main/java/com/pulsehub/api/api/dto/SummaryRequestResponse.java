package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Response payload for POST /api/v1/events/{cluster_id}/summarize.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record SummaryRequestResponse(
        @JsonProperty("cluster_id") String clusterId,
        @JsonProperty("summary_status") String summaryStatus,
        @JsonProperty("accepted") boolean accepted
) {
}
