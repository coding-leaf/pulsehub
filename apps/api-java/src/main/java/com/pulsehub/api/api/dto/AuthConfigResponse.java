package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AuthConfigResponse(
        @JsonProperty("turnstile_enabled") boolean turnstileEnabled,
        @JsonProperty("turnstile_site_key") String turnstileSiteKey,
        @JsonProperty("dev_code_preview_enabled") boolean devCodePreviewEnabled,
        @JsonProperty("otp_cooldown_seconds") int otpCooldownSeconds,
        @JsonProperty("otp_ttl_seconds") int otpTtlSeconds
) {
}
