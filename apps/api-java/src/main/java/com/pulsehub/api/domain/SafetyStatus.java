package com.pulsehub.api.domain;

/**
 * Fail-Closed safety gate states shared across ingestion, clustering, and synthesis.
 */
public enum SafetyStatus {
    PENDING("pending"),
    PASSED("passed"),
    BLOCKED("blocked");

    private final String value;

    SafetyStatus(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }
}
