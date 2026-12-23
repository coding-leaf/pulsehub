package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * User-defined custom AI intelligence report template aligned with contracts/mongodb-schema.md.
 */
@Document(collection = "report_templates")
public record ReportTemplateDocument(
        @Id String id,
        @Indexed(unique = true) @Field("template_id") String templateId,
        @Field("user_id") String userId,
        @Field("workspace_id") String workspaceId,
        @Field("name") String name,
        @Field("description") String description,
        @Field("sections") List<String> sections,
        @Field("tone_guide") String toneGuide,
        @Field("default_focus_note") String defaultFocusNote,
        @Field("created_at") Instant createdAt,
        @Field("updated_at") Instant updatedAt,
        @Field("schema_version") String schemaVersion
) {

    public static final String COLLECTION = "report_templates";
    public static final String CURRENT_SCHEMA_VERSION = "1.0";

    @PersistenceCreator
    public ReportTemplateDocument {
    }
}
