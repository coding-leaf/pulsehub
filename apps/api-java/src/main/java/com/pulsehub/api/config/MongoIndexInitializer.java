package com.pulsehub.api.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.stereotype.Component;

/**
 * Idempotently ensures Slice 1 MongoDB indexes on startup when enabled and MongoTemplate is present.
 * Never runs in offline {@code @WebMvcTest} slices.
 */
@Component
@ConditionalOnBean(MongoTemplate.class)
@ConditionalOnProperty(prefix = "pulsehub.mongo", name = "init-indexes-on-startup", havingValue = "true")
public class MongoIndexInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(MongoIndexInitializer.class);

    private final MongoTemplate mongoTemplate;

    public MongoIndexInitializer(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            ensureIndexes();
        } catch (Exception ex) {
            log.warn("Deferred MongoDB index initialization due to startup error: {}", ex.getMessage());
        }
    }

    public void ensureIndexes() {
        IndexOperations channels = mongoTemplate.indexOps("channels");
        channels.ensureIndex(new Index().on("channel_key", Sort.Direction.ASC).named("uk_channel_key").unique());
        channels.ensureIndex(new Index()
                .on("enabled", Sort.Direction.ASC)
                .on("sort_order", Sort.Direction.ASC)
                .named("idx_enabled_sort"));

        IndexOperations clusters = mongoTemplate.indexOps("event_clusters");
        clusters.ensureIndex(new Index().on("cluster_id", Sort.Direction.ASC).named("uk_cluster_id").unique());
        clusters.ensureIndex(new Index()
                .on("safety_status", Sort.Direction.ASC)
                .on("channel_key", Sort.Direction.ASC)
                .on("last_active_at", Sort.Direction.DESC)
                .named("idx_channel_active"));
        clusters.ensureIndex(new Index()
                .on("safety_status", Sort.Direction.ASC)
                .on("heat_score", Sort.Direction.DESC)
                .named("idx_safety_heat"));

        IndexOperations events = mongoTemplate.indexOps("events");
        events.ensureIndex(new Index().on("event_id", Sort.Direction.ASC).named("uk_event_id").unique());
        events.ensureIndex(new Index().on("cluster_id", Sort.Direction.ASC).named("uk_cluster_id").unique());
        events.ensureIndex(new Index()
                .on("safety_status", Sort.Direction.ASC)
                .on("channel_key", Sort.Direction.ASC)
                .on("heat_score", Sort.Direction.DESC)
                .named("idx_channel_heat"));
    }
}
