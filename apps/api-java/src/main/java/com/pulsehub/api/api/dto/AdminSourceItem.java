package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminSourceItem(
        @JsonProperty("source_id") String sourceId,
        @JsonProperty("name") String name,
        @JsonProperty("region") String region,
        @JsonProperty("connector_type") String connectorType,
        @JsonProperty("default_channel_key") String defaultChannelKey,
        @JsonProperty("use_proxy") boolean useProxy,
        @JsonProperty("max_items_per_run") int maxItemsPerRun,
        @JsonProperty("enabled") boolean enabled,
        @JsonProperty("circuit_state") String circuitState,
        @JsonProperty("failure_count") int failureCount,
        @JsonProperty("circuit_open_until") Instant circuitOpenUntil,
        @JsonProperty("last_fetched_at") Instant lastFetchedAt,
        @JsonProperty("last_error") String lastError,
        @JsonProperty("base_url") String baseUrl
) {

    public AdminSourceItem(
            String sourceId,
            String name,
            String region,
            String connectorType,
            String defaultChannelKey,
            boolean useProxy,
            int maxItemsPerRun,
            boolean enabled,
            String circuitState,
            int failureCount,
            Instant circuitOpenUntil,
            Instant lastFetchedAt,
            String lastError
    ) {
        this(
                sourceId,
                name,
                region,
                connectorType,
                defaultChannelKey,
                useProxy,
                maxItemsPerRun,
                enabled,
                circuitState,
                failureCount,
                circuitOpenUntil,
                lastFetchedAt,
                lastError,
                null
        );
    }
}
