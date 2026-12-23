package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;

public record SourceDirectoryResponse(
        List<SourceDirectoryItem> items,
        long total
) {

    public record SourceDirectoryItem(
            @JsonProperty("source_id") String sourceId,
            String name,
            @JsonProperty("channel_key") String channelKey,
            String region,
            @JsonProperty("connector_type") String connectorType,
            String status,
            @JsonProperty("last_fetched_at") Instant lastFetchedAt,
            @JsonProperty("recent_event_count_7d") long recentEventCount7d,
            @JsonProperty("run_count_7d") long runCount7d,
            @JsonProperty("fetch_success_rate_7d") Double fetchSuccessRate7d,
            @JsonProperty("effective_cluster_rate_7d") Double effectiveClusterRate7d,
            @JsonProperty("inserted_articles_7d") long insertedArticles7d
    ) {
        public SourceDirectoryItem(
                String sourceId,
                String name,
                String channelKey,
                String region,
                String connectorType,
                String status,
                Instant lastFetchedAt,
                long recentEventCount7d
        ) {
            this(sourceId, name, channelKey, region, connectorType, status, lastFetchedAt, recentEventCount7d,
                    0L, null, null, 0L);
        }
    }
}
