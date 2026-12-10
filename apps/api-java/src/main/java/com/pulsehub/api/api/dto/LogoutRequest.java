package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record LogoutRequest(
        @JsonProperty("all_devices") Boolean allDevices
) {

    public boolean isAllDevices() {
        return Boolean.TRUE.equals(allDevices);
    }
}
