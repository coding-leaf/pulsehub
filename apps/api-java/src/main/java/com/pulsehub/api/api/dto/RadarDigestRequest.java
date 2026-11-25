package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record RadarDigestRequest(
        @JsonProperty("force") Boolean force
) {
    public boolean isForce() {
        return Boolean.TRUE.equals(force);
    }
}
