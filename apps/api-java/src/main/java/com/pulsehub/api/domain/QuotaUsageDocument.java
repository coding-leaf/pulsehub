package com.pulsehub.api.domain;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Per-user daily quota counter aligned with contracts/mongodb-schema.md (v0.3).
 */
@Document(collection = "quota_usage")
public record QuotaUsageDocument(
        @Id String id,
        @Field("user_id") String userId,
        @Field("day") String day,
        @Field("metric") String metric,
        @Field("used") int used,
        @Field("limit") int limit,
        @Field("updated_at") Instant updatedAt,
        @Field("schema_version") String schemaVersion
) {
    public static final String CURRENT_SCHEMA_VERSION = "1.0";
}
