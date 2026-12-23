package com.pulsehub.api.config;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.stereotype.Component;

/**
 * Idempotently ensures Slice 1 and Slice 2 MongoDB indexes on startup when enabled.
 */
@Component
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
        ensureSlice1Indexes();
        ensureSlice2Indexes();
        ensureSlice3Indexes();
        ensureSlice5Indexes();
        ensureSlice13Indexes();
        ensureSlice14Indexes();
        ensureComplianceIndexes();
        ensureLibraryIndexes();
        ensureCommercialRedemptionIndexes();
        ensureOpenApiIndexes();
        ensureIntelReportIndexes();
    }

    private void ensureSlice1Indexes() {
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

    private void ensureSlice2Indexes() {
        IndexOperations users = mongoTemplate.indexOps("users");
        users.ensureIndex(new Index().on("user_id", Sort.Direction.ASC).named("uk_user_id").unique());
        users.ensureIndex(new Index().on("email", Sort.Direction.ASC).named("uk_email").unique());
        users.ensureIndex(new Index().on("rss_token", Sort.Direction.ASC).named("uk_rss_token").unique().sparse());

        IndexOperations radars = mongoTemplate.indexOps("radar_rules");
        radars.ensureIndex(new Index().on("radar_id", Sort.Direction.ASC).named("uk_radar_id").unique());
        radars.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("enabled", Sort.Direction.ASC)
                .named("idx_user_enabled"));

        IndexOperations notificationChannels = mongoTemplate.indexOps("notification_channels");
        notificationChannels.ensureIndex(new Index()
                .on("channel_config_id", Sort.Direction.ASC)
                .named("uk_channel_config_id")
                .unique());
        notificationChannels.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("channel_type", Sort.Direction.ASC)
                .named("idx_user_type"));

        IndexOperations deliveries = mongoTemplate.indexOps("delivery_logs");
        deliveries.ensureIndex(new Index().on("idempotency_key", Sort.Direction.ASC).named("uk_idempotency_key").unique());
        deliveries.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_user_created"));
        deliveries.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("channel_type", Sort.Direction.ASC)
                .on("read_at", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_user_inapp_read"));

        IndexOperations quotaUsage = mongoTemplate.indexOps("quota_usage");
        quotaUsage.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("day", Sort.Direction.ASC)
                .on("metric", Sort.Direction.ASC)
                .named("uk_user_day_metric")
                .unique());
    }

    private void ensureSlice3Indexes() {
        IndexOperations aiBudgetDaily = mongoTemplate.indexOps("ai_budget_daily");
        aiBudgetDaily.ensureIndex(new Index().on("day", Sort.Direction.ASC).named("uk_day").unique());
    }

    private void ensureSlice5Indexes() {
        IndexOperations radars = mongoTemplate.indexOps("radar_rules");
        radars.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("origin_cluster_id", Sort.Direction.ASC)
                .named("idx_user_origin"));
        radars.ensureIndex(new Index()
                .on("enabled", Sort.Direction.ASC)
                .on("digest_schedule_enabled", Sort.Direction.ASC)
                .named("idx_schedule_enabled"));

        IndexOperations deliveries = mongoTemplate.indexOps("delivery_logs");
        deliveries.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("radar_id", Sort.Direction.ASC)
                .on("channel_type", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_user_radar_inapp"));

        IndexOperations radarDigests = mongoTemplate.indexOps("radar_digests");
        radarDigests.ensureIndex(new Index().on("digest_id", Sort.Direction.ASC).named("uk_digest_id").unique());
        radarDigests.ensureIndex(new Index()
                .on("radar_id", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_radar_created"));
        radarDigests.ensureIndex(new Index()
                .on("created_at", Sort.Direction.ASC)
                .named("ttl_created_at")
                .expire(Duration.ofDays(90)));

        IndexOperations qaLogs = mongoTemplate.indexOps("qa_logs");
        qaLogs.ensureIndex(new Index().on("qa_id", Sort.Direction.ASC).named("uk_qa_id").unique());
        qaLogs.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_user_created"));
        qaLogs.ensureIndex(new Index()
                .on("created_at", Sort.Direction.ASC)
                .named("ttl_created_at")
                .expire(Duration.ofDays(30)));
    }

    private void ensureSlice13Indexes() {
        IndexOperations auditLogs = mongoTemplate.indexOps("admin_audit_logs");
        auditLogs.ensureIndex(new Index().on("audit_id", Sort.Direction.ASC).named("uk_audit_id").unique());
        auditLogs.ensureIndex(new Index().on("created_at", Sort.Direction.DESC).named("idx_created_at"));
        auditLogs.ensureIndex(new Index()
                .on("action", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_action_created"));
        auditLogs.ensureIndex(new Index()
                .on("actor_user_id", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_actor_created"));
        auditLogs.ensureIndex(new Index()
                .on("created_at", Sort.Direction.ASC)
                .named("ttl_created_at")
                .expire(Duration.ofDays(180)));
    }

    private void ensureSlice14Indexes() {
        IndexOperations deliveries = mongoTemplate.indexOps("delivery_logs");
        deliveries.ensureIndex(new Index()
                .on("created_at", Sort.Direction.ASC)
                .named("ttl_created_at")
                .expire(Duration.ofDays(90)));

        IndexOperations quotaUsage = mongoTemplate.indexOps("quota_usage");
        quotaUsage.ensureIndex(new Index()
                .on("updated_at", Sort.Direction.ASC)
                .named("ttl_updated_at")
                .expire(Duration.ofDays(180)));
    }

    private void ensureComplianceIndexes() {
        IndexOperations rules = mongoTemplate.indexOps("sensitive_word_rules");
        rules.ensureIndex(new Index().on("rule_id", Sort.Direction.ASC).named("uk_rule_id").unique());
        rules.ensureIndex(new Index()
                .on("term", Sort.Direction.ASC)
                .on("rule_type", Sort.Direction.ASC)
                .named("uk_term_type")
                .unique());
        rules.ensureIndex(new Index()
                .on("enabled", Sort.Direction.ASC)
                .on("rule_type", Sort.Direction.ASC)
                .named("idx_enabled_type"));
    }

    private void ensureLibraryIndexes() {
        IndexOperations savedEvents = mongoTemplate.indexOps("saved_events");
        savedEvents.ensureIndex(new Index().on("saved_id", Sort.Direction.ASC).named("uk_saved_id").unique());
        savedEvents.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("event_id", Sort.Direction.ASC)
                .named("uk_user_event")
                .unique());
        savedEvents.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("folder", Sort.Direction.ASC)
                .on("updated_at", Sort.Direction.DESC)
                .named("idx_user_folder_updated"));
    }

    private void ensureCommercialRedemptionIndexes() {
        IndexOperations redemptionCodes = mongoTemplate.indexOps("redemption_codes");
        redemptionCodes.ensureIndex(new Index().on("code_id", Sort.Direction.ASC).named("uk_code_id").unique());
        redemptionCodes.ensureIndex(new Index().on("code_hash", Sort.Direction.ASC).named("uk_code_hash").unique());
        redemptionCodes.ensureIndex(new Index()
                .on("batch_id", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_batch_created"));
        redemptionCodes.ensureIndex(new Index()
                .on("status", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_status_created"));

        IndexOperations planOrders = mongoTemplate.indexOps("plan_orders");
        planOrders.ensureIndex(new Index().on("order_id", Sort.Direction.ASC).named("uk_order_id").unique());
        planOrders.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_user_created"));
        planOrders.ensureIndex(new Index()
                .on("created_at", Sort.Direction.DESC)
                .named("idx_created_at"));
    }

    private void ensureOpenApiIndexes() {
        IndexOperations apiKeys = mongoTemplate.indexOps("api_keys");
        apiKeys.ensureIndex(new Index().on("key_id", Sort.Direction.ASC).named("uk_key_id").unique());
        apiKeys.ensureIndex(new Index().on("key_hash", Sort.Direction.ASC).named("uk_key_hash").unique());
        apiKeys.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("status", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_user_status_created"));
    }

    private void ensureIntelReportIndexes() {
        IndexOperations intelReports = mongoTemplate.indexOps("intel_reports");
        intelReports.ensureIndex(new Index().on("report_id", Sort.Direction.ASC).named("uk_report_id").unique());
        intelReports.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("updated_at", Sort.Direction.DESC)
                .named("idx_user_updated"));

        IndexOperations reportShares = mongoTemplate.indexOps("report_shares");
        reportShares.ensureIndex(new Index().on("share_id", Sort.Direction.ASC).named("uk_share_id").unique());
        reportShares.ensureIndex(new Index().on("token_hash", Sort.Direction.ASC).named("uk_token_hash").unique());
        reportShares.ensureIndex(new Index()
                .on("report_id", Sort.Direction.ASC)
                .on("created_at", Sort.Direction.DESC)
                .named("idx_report_created"));

        IndexOperations reportTemplates = mongoTemplate.indexOps("report_templates");
        reportTemplates.ensureIndex(new Index().on("template_id", Sort.Direction.ASC).named("uk_template_id").unique());
        reportTemplates.ensureIndex(new Index()
                .on("user_id", Sort.Direction.ASC)
                .on("updated_at", Sort.Direction.DESC)
                .named("idx_user_updated"));
    }
}
