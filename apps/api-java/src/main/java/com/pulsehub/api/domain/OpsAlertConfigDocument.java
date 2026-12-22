package com.pulsehub.api.domain;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Singleton runtime configuration document for operational failure alerts ({@code _id = "default"}).
 */
@Document(collection = OpsAlertConfigDocument.COLLECTION)
public record OpsAlertConfigDocument(
        @Id String id,
        @Field("webhook_url_encrypted") String webhookUrlEncrypted,
        @Field("webhook_url_masked") String webhookUrlMasked,
        @Field("alert_email") String alertEmail,
        @Field("cooldown_seconds") Integer cooldownSeconds,
        @Field("dlq_alert_threshold") Integer dlqAlertThreshold,
        @Field("updated_at") Instant updatedAt,
        @Field("updated_by") String updatedBy,
        @Field("schema_version") String schemaVersion
) {
    public static final String COLLECTION = "ops_alert_config";
    public static final String DEFAULT_ID = "default";
    public static final String CURRENT_SCHEMA_VERSION = "1.0";
    public static final String SCHEMA_VERSION = CURRENT_SCHEMA_VERSION;
}
