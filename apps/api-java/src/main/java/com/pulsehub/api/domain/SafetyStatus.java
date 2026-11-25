package com.pulsehub.api.domain;

import com.fasterxml.jackson.annotation.JsonValue;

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

    @JsonValue
    public String getValue() {
        return value;
    }

    /**
     * Fail-closed check: only an explicit {@code "passed"} value is treated as safe.
     */
    public static boolean isPassed(String raw) {
        return PASSED.value.equals(raw);
    }
}
