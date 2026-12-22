package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * In-corpus cited AI Q&A audit log aligned with contracts/mongodb-schema.md (v0.5).
 */
@Document(collection = "qa_logs")
public record QaLogDocument(
        @Id String id,
        @Indexed(unique = true) @Field("qa_id") String qaId,
        @Field("user_id") String userId,
        @Field("scope_type") String scopeType,
        @Field("scope_id") String scopeId,
        @Field("question") String question,
        @Field("answer") String answer,
        @Field("key_points") List<QaKeyPoint> keyPoints,
        @Field("citations") List<EventDocument.Citation> citations,
        @Field("insufficient_evidence") boolean insufficientEvidence,
        @Field("safety_status") String safetyStatus,
        @Field("model") String model,
        @Field("latency_ms") long latencyMs,
        @Field("created_at") Instant createdAt,
        @Field("schema_version") String schemaVersion
) {

    public static final String CURRENT_SCHEMA_VERSION = "1.0";

    public record QaKeyPoint(
            @Field("text") String text,
            @Field("cite_id") String citeId
    ) {
    }
}
