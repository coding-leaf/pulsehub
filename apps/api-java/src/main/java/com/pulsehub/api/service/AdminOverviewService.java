package com.pulsehub.api.service;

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
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    private static final double DEFAULT_BUDGET_LIMIT_USD = 5.0;

    private final UserRepository userRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EventRepository eventRepository;
    private final EventClusterRepository eventClusterRepository;
    private final MongoTemplate mongoTemplate;
    private final StringRedisTemplate redisTemplate;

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
                null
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
            StringRedisTemplate redisTemplate
    ) {
        this.userRepository = userRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.eventRepository = eventRepository;
        this.eventClusterRepository = eventClusterRepository;
        this.mongoTemplate = mongoTemplate;
        this.redisTemplate = redisTemplate;
    }

    public AdminOverviewResponse getOverview() {
        Instant now = Instant.now();
        Instant since24h = now.minus(Duration.ofHours(24));
        String todayUtc = LocalDate.ofInstant(now, ZoneOffset.UTC).toString();

        double aiBudgetUsedUsd = 0.0;
        double aiBudgetLimitUsd = DEFAULT_BUDGET_LIMIT_USD;
        boolean aiCircuitOpen = false;
        long sourcesEnabledTotal = 0L;
        long sourcesOpenCircuitTotal = 0L;
        long recentRunsFailed24h = 0L;

        if (mongoTemplate != null) {
            Document budgetDoc = mongoTemplate.findOne(
                    Query.query(Criteria.where("day").is(todayUtc)),
                    Document.class,
                    "ai_budget_daily"
            );
            if (budgetDoc != null) {
                aiBudgetUsedUsd = toDouble(budgetDoc.get("total_cost_usd"), 0.0);
                double limit = toDouble(budgetDoc.get("budget_limit_usd"), DEFAULT_BUDGET_LIMIT_USD);
                aiBudgetLimitUsd = limit > 0.0 ? limit : DEFAULT_BUDGET_LIMIT_USD;
                aiCircuitOpen = Boolean.TRUE.equals(budgetDoc.get("circuit_open"));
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
                sourcesEnabledTotal,
                sourcesOpenCircuitTotal,
                dlqCount,
                recentRunsFailed24h
        );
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
}
