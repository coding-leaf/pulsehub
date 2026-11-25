package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record NotificationChannelCreateRequest(
        @JsonProperty("channel_type") @NotBlank String channelType,
        @Size(max = 50) String label,
        @NotBlank @Size(min = 3, max = 512) String target,
        Boolean enabled
) {
}
