package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AdminOverviewResponse;
import com.pulsehub.api.domain.SafetyStatus;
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
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Provides RBAC-protected overview counts, AI daily budget state, and source circuit status for administrators.
 */
@Service
public class AdminOverviewService {

    private static final double DEFAULT_BUDGET_LIMIT_USD = 5.0;

    private final UserRepository userRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EventRepository eventRepository;
    private final EventClusterRepository eventClusterRepository;
    private final MongoTemplate mongoTemplate;

    public AdminOverviewService(
            UserRepository userRepository,
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            MongoTemplate mongoTemplate
    ) {
        this.userRepository = userRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.eventRepository = eventRepository;
        this.eventClusterRepository = eventClusterRepository;
        this.mongoTemplate = mongoTemplate;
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
        }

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
                sourcesOpenCircuitTotal
        );
    }

    private static double toDouble(Object value, double fallback) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        return fallback;
    }
}
