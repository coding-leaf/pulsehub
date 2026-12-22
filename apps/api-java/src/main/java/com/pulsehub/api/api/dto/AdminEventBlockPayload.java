package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record AdminEventBlockPayload(
        @JsonProperty("event_id") String eventId,
        @JsonProperty("cluster_id") String clusterId,
        @JsonProperty("safety_status") String safetyStatus,
        @JsonProperty("safety_reason") String safetyReason,
        @JsonProperty("articles_blocked") long articlesBlocked,
        @JsonProperty("qdrant_sync_queued") boolean qdrantSyncQueued,
        @JsonProperty("command_id") String commandId,
        @JsonProperty("already_blocked") boolean alreadyBlocked
) {
}
