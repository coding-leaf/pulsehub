package com.pulsehub.api.quota;

/**
 * Daily per-user quota metric names aligned with contracts/openapi-skeleton.yaml (v0.3).
 */
public enum QuotaMetric {
    RADAR_MATCHES("radar_matches"),
    WEBHOOK_PUSHES("webhook_pushes"),
    EXPORTS("exports"),
    API_REQUESTS("api_requests");

    private final String key;

    QuotaMetric(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }
}
