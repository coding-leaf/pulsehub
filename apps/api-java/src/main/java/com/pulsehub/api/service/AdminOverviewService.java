package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AdminAiBudgetConfigPayload;
import com.pulsehub.api.api.dto.AdminOverviewResponse;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Provides RBAC-protected overview counts, AI daily budget state, source circuit status,
 * DLQ backlog size, and recent failed pipeline runs for administrators.
 */
@Service
public class AdminOverviewService {

    private static final Logger log = LoggerFactory.getLogger(AdminOverviewService.class);
    private static final double DEFAULT_BUDGET_LIMIT_USD = AdminAiBillingService.DEFAULT_DAILY_BUDGET_USD;
    private static final long DEFAULT_TOKEN_LIMIT = AdminAiBillingService.DEFAULT_DAILY_TOKEN_LIMIT;

    private final UserRepository userRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EventRepository eventRepository;
    private final EventClusterRepository eventClusterRepository;
    private final MongoTemplate mongoTemplate;
    private final StringRedisTemplate redisTemplate;
    private final AdminAiBillingService adminAiBillingService;

    public AdminOverviewService(
            UserRepository userRepository,
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            MongoTemplate mongoTemplate
    ) {
        this(
                userRepository,
                radarRuleRepository,
                deliveryLogRepository,
                eventRepository,
                eventClusterRepository,
                mongoTemplate,
                null,
                (AdminAiBillingService) null
        );
    }

    public AdminOverviewService(
            UserRepository userRepository,
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            MongoTemplate mongoTemplate,
            StringRedisTemplate redisTemplate
    ) {
        this(
                userRepository,
                radarRuleRepository,
                deliveryLogRepository,
                eventRepository,
                eventClusterRepository,
                mongoTemplate,
                redisTemplate,
                (AdminAiBillingService) null
        );
    }

    @Autowired
    public AdminOverviewService(
            UserRepository userRepository,
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            MongoTemplate mongoTemplate,
            StringRedisTemplate redisTemplate,
            ObjectProvider<AdminAiBillingService> adminAiBillingServiceProvider
    ) {
        this(
                userRepository,
                radarRuleRepository,
                deliveryLogRepository,
                eventRepository,
                eventClusterRepository,
                mongoTemplate,
                redisTemplate,
                adminAiBillingServiceProvider != null ? adminAiBillingServiceProvider.getIfAvailable() : null
        );
    }

    public AdminOverviewService(
            UserRepository userRepository,
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            MongoTemplate mongoTemplate,
            StringRedisTemplate redisTemplate,
            AdminAiBillingService adminAiBillingService
    ) {
        this.userRepository = userRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.eventRepository = eventRepository;
        this.eventClusterRepository = eventClusterRepository;
        this.mongoTemplate = mongoTemplate;
        this.redisTemplate = redisTemplate;
        this.adminAiBillingService = adminAiBillingService;
    }

    public AdminOverviewResponse getOverview() {
        Instant now = Instant.now();
        Instant since24h = now.minus(Duration.ofHours(24));
        String todayUtc = LocalDate.ofInstant(now, ZoneOffset.UTC).toString();

        double aiBudgetUsedUsd = 0.0;
        double aiBudgetLimitUsd = DEFAULT_BUDGET_LIMIT_USD;
        boolean aiCircuitOpen = false;
        long aiTokensUsedToday = 0L;
        long aiTokenLimitToday = DEFAULT_TOKEN_LIMIT;
        boolean aiEmergencyStop = false;
        long sourcesEnabledTotal = 0L;
        long sourcesOpenCircuitTotal = 0L;
        long recentRunsFailed24h = 0L;

        Optional<AdminAiBudgetConfigPayload> storedConfig = resolveStoredConfig();
        if (storedConfig.isPresent()) {
            AdminAiBudgetConfigPayload config = storedConfig.get();
            aiBudgetLimitUsd = config.dailyBudgetUsd();
            aiTokenLimitToday = config.dailyTokenLimit();
            aiEmergencyStop = config.emergencyStop();
        }

        if (mongoTemplate != null) {
            Document budgetDoc = mongoTemplate.findOne(
                    Query.query(Criteria.where("day").is(todayUtc)),
                    Document.class,
                    "ai_budget_daily"
            );
            if (budgetDoc != null) {
                aiBudgetUsedUsd = toDouble(budgetDoc.get("total_cost_usd"), 0.0);
                aiTokensUsedToday = Math.max(0L, toLong(budgetDoc.get("total_tokens"), 0L));
                aiCircuitOpen = Boolean.TRUE.equals(budgetDoc.get("circuit_open"));
                if (storedConfig.isEmpty()) {
                    double limit = toDouble(budgetDoc.get("budget_limit_usd"), DEFAULT_BUDGET_LIMIT_USD);
                    aiBudgetLimitUsd = limit > 0.0 ? limit : DEFAULT_BUDGET_LIMIT_USD;
                    long docTokenLimit = toLong(budgetDoc.get("token_limit"), DEFAULT_TOKEN_LIMIT);
                    aiTokenLimitToday = docTokenLimit > 0L ? docTokenLimit : DEFAULT_TOKEN_LIMIT;
                }
            }

            sourcesEnabledTotal = mongoTemplate.count(
                    Query.query(Criteria.where("enabled").is(true)),
                    "sources"
            );
            sourcesOpenCircuitTotal = mongoTemplate.count(
                    Query.query(Criteria.where("circuit_state").is("open")),
                    "sources"
            );
            recentRunsFailed24h = mongoTemplate.count(
                    Query.query(Criteria.where("status").is("failed").and("started_at").gte(since24h)),
                    "pipeline_runs"
            );
        }

        long dlqCount = safeDlqSize();

        return new AdminOverviewResponse(
                userRepository.count(),
                radarRuleRepository.countByEnabledTrue(),
                deliveryLogRepository.countByStatusAndCreatedAtGreaterThanEqual("sent", since24h),
                eventRepository.countBySafetyStatus(SafetyStatus.PASSED.getValue()),
                eventClusterRepository.countBySafetyStatus(SafetyStatus.BLOCKED.getValue()),
                aiBudgetUsedUsd,
                aiBudgetLimitUsd,
                aiCircuitOpen,
                aiTokensUsedToday,
                aiTokenLimitToday,
                aiEmergencyStop,
                sourcesEnabledTotal,
                sourcesOpenCircuitTotal,
                dlqCount,
                recentRunsFailed24h
        );
    }

    private Optional<AdminAiBudgetConfigPayload> resolveStoredConfig() {
        if (adminAiBillingService != null) {
            return adminAiBillingService.findStoredConfig();
        }
        if (mongoTemplate == null) {
            return Optional.empty();
        }
        Document doc = mongoTemplate.findOne(
                Query.query(Criteria.where("_id").is(AdminAiBillingService.GLOBAL_CONFIG_ID)),
                Document.class,
                AdminAiBillingService.COLLECTION_CONFIG
        );
        if (doc == null) {
            return Optional.empty();
        }
        double limit = toDouble(doc.get("daily_budget_usd"), DEFAULT_BUDGET_LIMIT_USD);
        long tokenLimit = toLong(doc.get("daily_token_limit"), DEFAULT_TOKEN_LIMIT);
        return Optional.of(new AdminAiBudgetConfigPayload(
                limit > 0.0 ? limit : DEFAULT_BUDGET_LIMIT_USD,
                tokenLimit > 0L ? tokenLimit : DEFAULT_TOKEN_LIMIT,
                AdminAiBillingService.DEFAULT_PROMPT_USD_PER_1M,
                AdminAiBillingService.DEFAULT_COMPLETION_USD_PER_1M,
                AdminAiBillingService.DEFAULT_USD_TO_CNY_RATE,
                Boolean.TRUE.equals(doc.get("emergency_stop")),
                null,
                null,
                null
        ));
    }

    private long safeDlqSize() {
        if (redisTemplate == null) {
            return 0L;
        }
        try {
            Long size = redisTemplate.opsForStream().size(StreamTopics.DLQ);
            return size != null ? Math.max(0L, size) : 0L;
        } catch (Exception ex) {
            log.debug("Failed to read DLQ stream size: {}", ex.getMessage());
            return 0L;
        }
    }

    private static double toDouble(Object value, double fallback) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        return fallback;
    }

    private static long toLong(Object value, long fallback) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return fallback;
    }
}
