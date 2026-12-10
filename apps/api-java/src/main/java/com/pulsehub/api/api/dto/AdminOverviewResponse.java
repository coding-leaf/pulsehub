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
        @JsonProperty("blocked_clusters_total") long blockedClustersTotal,
        @JsonProperty("ai_budget_used_usd") double aiBudgetUsedUsd,
        @JsonProperty("ai_budget_limit_usd") double aiBudgetLimitUsd,
        @JsonProperty("ai_circuit_open") boolean aiCircuitOpen,
        @JsonProperty("ai_tokens_used_today") long aiTokensUsedToday,
        @JsonProperty("ai_token_limit_today") long aiTokenLimitToday,
        @JsonProperty("ai_emergency_stop") boolean aiEmergencyStop,
        @JsonProperty("sources_enabled_total") long sourcesEnabledTotal,
        @JsonProperty("sources_open_circuit_total") long sourcesOpenCircuitTotal,
        @JsonProperty("dlq_count") long dlqCount,
        @JsonProperty("recent_runs_failed_24h") long recentRunsFailed24h
) {

    public AdminOverviewResponse(
            long usersTotal,
            long activeRadarsTotal,
            long deliveries24h,
            long passedEventsTotal,
            long blockedClustersTotal
    ) {
        this(
                usersTotal,
                activeRadarsTotal,
                deliveries24h,
                passedEventsTotal,
                blockedClustersTotal,
                0.0,
                5.0,
                false,
                0L,
                2_000_000L,
                false,
                0L,
                0L,
                0L,
                0L
        );
    }

    public AdminOverviewResponse(
            long usersTotal,
            long activeRadarsTotal,
            long deliveries24h,
            long passedEventsTotal,
            long blockedClustersTotal,
            double aiBudgetUsedUsd,
            double aiBudgetLimitUsd,
            boolean aiCircuitOpen,
            long sourcesEnabledTotal,
            long sourcesOpenCircuitTotal
    ) {
        this(
                usersTotal,
                activeRadarsTotal,
                deliveries24h,
                passedEventsTotal,
                blockedClustersTotal,
                aiBudgetUsedUsd,
                aiBudgetLimitUsd,
                aiCircuitOpen,
                0L,
                2_000_000L,
                false,
                sourcesEnabledTotal,
                sourcesOpenCircuitTotal,
                0L,
                0L
        );
    }

    public AdminOverviewResponse(
            long usersTotal,
            long activeRadarsTotal,
            long deliveries24h,
            long passedEventsTotal,
            long blockedClustersTotal,
            double aiBudgetUsedUsd,
            double aiBudgetLimitUsd,
            boolean aiCircuitOpen,
            long sourcesEnabledTotal,
            long sourcesOpenCircuitTotal,
            long dlqCount,
            long recentRunsFailed24h
    ) {
        this(
                usersTotal,
                activeRadarsTotal,
                deliveries24h,
                passedEventsTotal,
                blockedClustersTotal,
                aiBudgetUsedUsd,
                aiBudgetLimitUsd,
                aiCircuitOpen,
                0L,
                2_000_000L,
                false,
                sourcesEnabledTotal,
                sourcesOpenCircuitTotal,
                dlqCount,
                recentRunsFailed24h
        );
    }
}
