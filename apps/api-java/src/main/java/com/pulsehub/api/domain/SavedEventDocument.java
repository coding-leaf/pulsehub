package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Personal intelligence library bookmark/annotation document.
 * Collection: {@code saved_events}.
 */
@Document(collection = "saved_events")
public record SavedEventDocument(
        @Id String id,
        @Field("saved_id") String savedId,
        @Field("user_id") String userId,
        @Field("event_id") String eventId,
        @Field("cluster_id") String clusterId,
        @Field("folder") String folder,
        @Field("tags") List<String> tags,
        @Field("note") String note,
        @Field("pinned") boolean pinned,
        @Field("created_at") Instant createdAt,
        @Field("updated_at") Instant updatedAt,
        @Field("schema_version") String schemaVersion
) {

    public static final String DEFAULT_FOLDER = "默认收藏";
    public static final String CURRENT_SCHEMA_VERSION = "1.0";

    public SavedEventDocument withUpdate(
            String nextFolder,
            List<String> nextTags,
            String nextNote,
            boolean nextPinned,
            Instant nextUpdatedAt
    ) {
        return new SavedEventDocument(
                id,
                savedId,
                userId,
                eventId,
                clusterId,
                nextFolder,
                nextTags,
                nextNote,
                nextPinned,
                createdAt,
                nextUpdatedAt,
                schemaVersion != null ? schemaVersion : CURRENT_SCHEMA_VERSION
        );
    }
}
