package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record AdminSourceTestPayload(
        @JsonProperty("source_id") String sourceId,
        @JsonProperty("ok") boolean ok,
        @JsonProperty("status_code") Integer statusCode,
        @JsonProperty("latency_ms") long latencyMs,
        @JsonProperty("content_type") String contentType,
        @JsonProperty("preview_count") int previewCount,
        @JsonProperty("proxy_skipped") boolean proxySkipped,
        @JsonProperty("detail") String detail
) {
}
