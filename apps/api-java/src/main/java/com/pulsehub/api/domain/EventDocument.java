package com.pulsehub.api.domain;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Stage-2 objective multi-source synthesis read model aligned with contracts/mongodb-schema.md (v0.2).
 */
@Document(collection = "events")
public record EventDocument(
        @Id String id,
        @Indexed(unique = true) @Field("event_id") String eventId,
        @Indexed(unique = true) @Field("cluster_id") String clusterId,
        @Field("channel_key") String channelKey,
        @Field("title") String title,
        @Field("summary_lead") String summaryLead,
        @Field("cover_image_url") String coverImageUrl,
        @Field("key_metrics") List<KeyMetric> keyMetrics,
        @Field("source_mosaic") List<SourceMosaic> sourceMosaic,
        @Field("timeline") List<TimelineNode> timeline,
        @Field("citations") List<Citation> citations,
        @Field("source_names") List<String> sourceNames,
        @Field("article_count") int articleCount,
        @Field("distinct_sources") int distinctSources,
        @Field("safety_status") String safetyStatus,
        @Field("no_investment_advice_checked") boolean noInvestmentAdviceChecked,
        @Field("heat_score") double heatScore,
        @Field("published_at") Instant publishedAt,
        @Field("updated_at") Instant updatedAt,
        @Field("schema_version") String schemaVersion
) {

    public static final String CURRENT_SCHEMA_VERSION = "1.0";

    public record KeyMetric(
            @Field("label") String label,
            @Field("value") String value,
            @Field("context") String context,
            @Field("cite_id") String citeId
    ) {
    }

    public record SourceMosaic(
            @Field("source_id") String sourceId,
            @Field("source_name") String sourceName,
            @Field("angle") String angle,
            @Field("cite_id") String citeId
    ) {
    }

    public record TimelineNode(
            @Field("ts") Instant ts,
            @Field("node_type") String nodeType,
            @Field("fact") String fact,
            @Field("cite_id") String citeId
    ) {
    }

    public record Citation(
            @Field("cite_id") String citeId,
            @Field("article_id") String articleId,
            @Field("url") String url,
            @Field("source_name") String sourceName,
            @Field("title") String title,
            @Field("verbatim_quote") String verbatimQuote,
            @Field("event_id") String eventId,
            @Field("cluster_id") String clusterId
    ) {

        @PersistenceCreator
        public Citation {
        }

        public Citation(
                String citeId,
                String articleId,
                String url,
                String sourceName,
                String title,
                String verbatimQuote
        ) {
            this(citeId, articleId, url, sourceName, title, verbatimQuote, null, null);
        }

        public Citation(
                String citeId,
                String articleId,
                String url,
                String sourceName,
                String title,
                String verbatimQuote,
                String eventId
        ) {
            this(citeId, articleId, url, sourceName, title, verbatimQuote, eventId, null);
        }

        public String resolvedEventId() {
            if (eventId != null && !eventId.isBlank()) {
                return eventId;
            }
            if (clusterId != null && !clusterId.isBlank()) {
                return clusterId;
            }
            return null;
        }
    }
}
