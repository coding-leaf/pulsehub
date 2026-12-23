package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Idempotent multi-channel delivery log and in-app inbox item aligned with contracts/mongodb-schema.md.
 */
@Document(collection = "delivery_logs")
public record DeliveryLogDocument(
        @Id String id,
        @Field("delivery_id") String deliveryId,
        @Indexed(unique = true) @Field("idempotency_key") String idempotencyKey,
        @Field("user_id") String userId,
        @Field("radar_id") String radarId,
        @Field("radar_name") String radarName,
        @Field("event_id") String eventId,
        @Field("event_title") String eventTitle,
        @Field("event_summary_lead") String eventSummaryLead,
        @Field("channel_key") String channelKey,
        @Field("channel_type") String channelType,
        @Field("channel_config_id") String channelConfigId,
        @Field("match_score") double matchScore,
        @Field("matched_terms") List<String> matchedTerms,
        @Field("status") String status,
        @Field("read_at") Instant readAt,
        @Field("attempt_count") int attemptCount,
        @Field("error_message") String errorMessage,
        @Field("sent_at") Instant sentAt,
        @Field("created_at") Instant createdAt,
        @Field("schema_version") String schemaVersion,
        @Field("alert_type") String alertType,
        @Field("alert_reason") String alertReason
) {

    public static final String CURRENT_SCHEMA_VERSION = "1.0";
    public static final String DEFAULT_ALERT_TYPE = "new_match";

    @PersistenceCreator
    public DeliveryLogDocument {
    }

    public String effectiveAlertType() {
        return (alertType == null || alertType.isBlank()) ? DEFAULT_ALERT_TYPE : alertType.trim();
    }

    /**
     * Backward-compatible 21-arg constructor for pre-Slice-4 callers and tests.
     */
    public DeliveryLogDocument(
            String id,
            String deliveryId,
            String idempotencyKey,
            String userId,
            String radarId,
            String radarName,
            String eventId,
            String eventTitle,
            String eventSummaryLead,
            String channelKey,
            String channelType,
            String channelConfigId,
            double matchScore,
            List<String> matchedTerms,
            String status,
            Instant readAt,
            int attemptCount,
            String errorMessage,
            Instant sentAt,
            Instant createdAt,
            String schemaVersion
    ) {
        this(
                id, deliveryId, idempotencyKey, userId, radarId, radarName, eventId, eventTitle,
                eventSummaryLead, channelKey, channelType, channelConfigId, matchScore, matchedTerms,
                status, readAt, attemptCount, errorMessage, sentAt, createdAt, schemaVersion,
                DEFAULT_ALERT_TYPE, null
        );
    }

    /**
     * Backward-compatible 20-arg constructor for pre-Slice-10 callers and tests.
     */
    public DeliveryLogDocument(
            String id,
            String deliveryId,
            String idempotencyKey,
            String userId,
            String radarId,
            String radarName,
            String eventId,
            String eventTitle,
            String eventSummaryLead,
            String channelKey,
            String channelType,
            double matchScore,
            List<String> matchedTerms,
            String status,
            Instant readAt,
            int attemptCount,
            String errorMessage,
            Instant sentAt,
            Instant createdAt,
            String schemaVersion
    ) {
        this(
                id, deliveryId, idempotencyKey, userId, radarId, radarName, eventId, eventTitle,
                eventSummaryLead, channelKey, channelType, null, matchScore, matchedTerms,
                status, readAt, attemptCount, errorMessage, sentAt, createdAt, schemaVersion,
                DEFAULT_ALERT_TYPE, null
        );
    }
}
