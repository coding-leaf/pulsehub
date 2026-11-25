package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Personal topic radar rule document aligned with contracts/mongodb-schema.md (v0.3).
 */
@Document(collection = "radar_rules")
public record RadarRuleDocument(
        @Id String id,
        @Indexed(unique = true) @Field("radar_id") String radarId,
        @Field("user_id") String userId,
        @Field("workspace_id") String workspaceId,
        @Field("name") String name,
        @Field("keywords") List<String> keywords,
        @Field("entities") List<String> entities,
        @Field("semantic_query") String semanticQuery,
        @Field("channel_keys") List<String> channelKeys,
        @Field("qdrant_point_id") Long qdrantPointId,
        @Field("min_match_score") double minMatchScore,
        @Field("enabled") boolean enabled,
        @Field("last_matched_at") Instant lastMatchedAt,
        @Field("created_at") Instant createdAt,
        @Field("updated_at") Instant updatedAt,
        @Field("schema_version") String schemaVersion
) {
}
