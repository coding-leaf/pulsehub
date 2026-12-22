package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * 72h incremental event cluster document aligned with contracts/mongodb-schema.md (v0.2).
 */
@Document(collection = "event_clusters")
public record EventClusterDocument(
        @Id String id,
        @Indexed(unique = true) @Field("cluster_id") String clusterId,
        @Field("channel_key") String channelKey,
        @Field("representative_title") String representativeTitle,
        @Field("cover_image_url") String coverImageUrl,
        @Field("article_count") int articleCount,
        @Field("distinct_sources") int distinctSources,
        @Field("source_ids") List<String> sourceIds,
        @Field("source_names") List<String> sourceNames,
        @Field("article_ids") List<String> articleIds,
        @Field("centroid_vector") List<Double> centroidVector,
        @Field("heat_score") double heatScore,
        @Field("safety_status") String safetyStatus,
        @Field("safety_reason") String safetyReason,
        @Field("summary_status") String summaryStatus,
        @Field("first_seen_at") Instant firstSeenAt,
        @Field("last_active_at") Instant lastActiveAt,
        @Field("updated_at") Instant updatedAt,
        @Field("schema_version") String schemaVersion
) {
    public static final String CURRENT_SCHEMA_VERSION = "1.0";
}
