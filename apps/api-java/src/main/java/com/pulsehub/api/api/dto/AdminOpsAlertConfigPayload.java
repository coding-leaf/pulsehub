package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;

/**
 * Public-safe admin view of effective ops alert runtime configuration (never exposes plaintext webhook URL).
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminOpsAlertConfigPayload(
        @JsonProperty("source") String source,
        @JsonProperty("webhook_configured") boolean webhookConfigured,
        @JsonProperty("webhook_source") String webhookSource,
        @JsonProperty("webhook_channel_type") String webhookChannelType,
        @JsonProperty("webhook_url_masked") String webhookUrlMasked,
        @JsonProperty("email_configured") boolean emailConfigured,
        @JsonProperty("email_source") String emailSource,
        @JsonProperty("alert_email") String alertEmail,
        @JsonProperty("cooldown_seconds") int cooldownSeconds,
        @JsonProperty("dlq_alert_threshold") int dlqAlertThreshold,
        @JsonProperty("env_webhook_fallback_available") boolean envWebhookFallbackAvailable,
        @JsonProperty("env_email_fallback_available") boolean envEmailFallbackAvailable,
        @JsonProperty("updated_at") Instant updatedAt,
        @JsonProperty("updated_by") String updatedBy
) {
}
