package com.pulsehub.api.domain;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Synthesis lifecycle states for {@code event_clusters.summary_status}.
 */
public enum SummaryStatus {
    PENDING("pending"),
    GENERATING("generating"),
    READY("ready"),
    FAILED("failed"),
    BLOCKED("blocked");

    private final String value;

    SummaryStatus(String value) {
        this.value = value;
    }

    @JsonValue
    public String getValue() {
        return value;
    }

    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return PENDING.value;
        }
        for (SummaryStatus status : values()) {
            if (status.value.equals(raw)) {
                return status.value;
            }
        }
        return PENDING.value;
    }
}
