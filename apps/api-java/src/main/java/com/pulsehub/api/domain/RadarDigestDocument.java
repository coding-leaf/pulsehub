package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Persisted radar AI stage digest history aligned with contracts/mongodb-schema.md (v0.5).
 */
@Document(collection = "radar_digests")
public record RadarDigestDocument(
        @Id String id,
        @Indexed(unique = true) @Field("digest_id") String digestId,
        @Field("radar_id") String radarId,
        @Field("user_id") String userId,
        @Field("summary") String summary,
        @Field("key_changes") List<RadarRuleDocument.RadarDigestSnapshot.DigestKeyChange> keyChanges,
        @Field("citations") List<EventDocument.Citation> citations,
        @Field("covered_event_count") int coveredEventCount,
        @Field("source_event_ids") List<String> sourceEventIds,
        @Field("model") String model,
        @Field("created_at") Instant createdAt,
        @Field("schema_version") String schemaVersion
) {
    public static final String CURRENT_SCHEMA_VERSION = "1.0";
}
