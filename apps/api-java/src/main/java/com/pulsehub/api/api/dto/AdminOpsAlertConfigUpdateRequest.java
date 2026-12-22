package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.NotNull;

/**
 * Admin request to update singleton {@code ops_alert_config}.
 * Leave {@code webhook_url} blank/omitted to keep the existing saved webhook; set {@code clear_webhook_url=true} to remove the DB override.
 * Omit {@code alert_email} (null) to keep the existing DB email; pass {@code ""} or {@code clear_alert_email=true} to remove the DB override.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminOpsAlertConfigUpdateRequest(
        @JsonProperty("webhook_url") String webhookUrl,
        @JsonProperty("clear_webhook_url") Boolean clearWebhookUrl,
        @JsonProperty("alert_email") String alertEmail,
        @JsonProperty("clear_alert_email") Boolean clearAlertEmail,
        @NotNull @JsonProperty("cooldown_seconds") Integer cooldownSeconds,
        @NotNull @JsonProperty("dlq_alert_threshold") Integer dlqAlertThreshold
) {
}
