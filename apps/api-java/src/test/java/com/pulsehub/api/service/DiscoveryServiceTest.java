package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.SourceDirectoryResponse;
import com.pulsehub.api.api.dto.SourceDirectoryResponse.SourceDirectoryItem;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

class DiscoveryServiceTest {

    @Test
    void sourceDirectoryAggregates7dFetchSuccessAndClusterRatesAndReturnsNullWithoutSamples() {
        MongoTemplate mongo = mock(MongoTemplate.class);
        DiscoveryService service = new DiscoveryService(mongo, (ComplianceLexiconService) null);
        Instant now = Instant.now();

        when(mongo.find(any(Query.class), eq(Document.class), eq("sources"))).thenReturn(List.of(
                new Document("source_id", "src_active")
                        .append("name", "新华社")
                        .append("default_channel_key", "policy_macro")
                        .append("region", "domestic")
                        .append("connector_type", "rss")
                        .append("circuit_state", "closed")
                        .append("failure_count", 0)
                        .append("last_fetched_at", Date.from(now)),
                new Document("source_id", "src_empty")
                        .append("name", "财新网")
                        .append("default_channel_key", "business_industry")
                        .append("region", "domestic")
                        .append("connector_type", "rss")
                        .append("circuit_state", "closed")
                        .append("failure_count", 0)
        ));

        when(mongo.find(any(Query.class), eq(Document.class), eq("events"))).thenReturn(List.of());

        when(mongo.find(any(Query.class), eq(Document.class), eq("pipeline_runs"))).thenReturn(List.of(
                new Document("sources_stats", List.of(
                        Map.of("source_id", "src_active", "status", "ok", "inserted", 5),
                        Map.of("source_id", "src_active", "status", "succeeded", "inserted", 3)
                )),
                new Document("sources_stats", List.of(
                        Map.of("source_id", "src_active", "status", "failed", "inserted", 0)
                ))
        ));

        when(mongo.find(any(Query.class), eq(Document.class), eq("raw_articles"))).thenReturn(List.of(
                new Document("source_id", "src_active").append("safety_status", "passed").append("cluster_id", "evt_1"),
                new Document("source_id", "src_active").append("safety_status", "passed").append("cluster_id", "evt_2"),
                new Document("source_id", "src_active").append("safety_status", "passed").append("cluster_id", "   "),
                new Document("source_id", "src_active").append("safety_status", "blocked").append("cluster_id", "evt_3"),
                new Document("source_id", "src_active").append("safety_status", "pending")
        ));

        SourceDirectoryResponse response = service.getSourceDirectory(null, null);
        assertThat(response.total()).isEqualTo(2L);

        SourceDirectoryItem active = response.items().get(0);
        assertThat(active.sourceId()).isEqualTo("src_active");
        assertThat(active.runCount7d()).isEqualTo(3L);
        assertThat(active.insertedArticles7d()).isEqualTo(8L);
        assertThat(active.fetchSuccessRate7d()).isEqualTo(66.7);
        assertThat(active.effectiveClusterRate7d()).isEqualTo(40.0);

        SourceDirectoryItem empty = response.items().get(1);
        assertThat(empty.sourceId()).isEqualTo("src_empty");
        assertThat(empty.runCount7d()).isZero();
        assertThat(empty.insertedArticles7d()).isZero();
        assertThat(empty.fetchSuccessRate7d()).isNull();
        assertThat(empty.effectiveClusterRate7d()).isNull();
    }

    @Test
    void legacy8ArgSourceDirectoryItemConstructorDefaultsMetricsToZeroAndNull() {
        Instant now = Instant.now();
        SourceDirectoryItem item = new SourceDirectoryItem(
                "src_1", "Test", "ai_tech", "domestic", "rss", "healthy", now, 4L
        );
        assertThat(item.runCount7d()).isZero();
        assertThat(item.insertedArticles7d()).isZero();
        assertThat(item.fetchSuccessRate7d()).isNull();
        assertThat(item.effectiveClusterRate7d()).isNull();
    }
}
