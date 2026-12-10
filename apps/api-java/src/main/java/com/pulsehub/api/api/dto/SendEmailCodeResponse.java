package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record SendEmailCodeResponse(
        @JsonProperty("sent") boolean sent,
        @JsonProperty("purpose") String purpose,
        @JsonProperty("cooldown_seconds") int cooldownSeconds,
        @JsonProperty("expires_in_seconds") int expiresInSeconds,
        @JsonProperty("delivery_mode") String deliveryMode,
        @JsonProperty("dev_preview_code") String devPreviewCode
) {
}
