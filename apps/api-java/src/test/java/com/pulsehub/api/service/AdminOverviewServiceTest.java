package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.AdminOverviewResponse;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

class AdminOverviewServiceTest {

    private UserRepository userRepository;
    private RadarRuleRepository radarRuleRepository;
    private DeliveryLogRepository deliveryLogRepository;
    private EventRepository eventRepository;
    private EventClusterRepository eventClusterRepository;
    private MongoTemplate mongoTemplate;
    private AdminOverviewService service;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        radarRuleRepository = mock(RadarRuleRepository.class);
        deliveryLogRepository = mock(DeliveryLogRepository.class);
        eventRepository = mock(EventRepository.class);
        eventClusterRepository = mock(EventClusterRepository.class);
        mongoTemplate = mock(MongoTemplate.class);
        service = new AdminOverviewService(
                userRepository,
                radarRuleRepository,
                deliveryLogRepository,
                eventRepository,
                eventClusterRepository,
                mongoTemplate
        );

        when(userRepository.count()).thenReturn(10L);
        when(radarRuleRepository.countByEnabledTrue()).thenReturn(5L);
        when(deliveryLogRepository.countByStatusAndCreatedAtGreaterThanEqual(eq("sent"), any())).thenReturn(20L);
        when(eventRepository.countBySafetyStatus("passed")).thenReturn(30L);
        when(eventClusterRepository.countBySafetyStatus("blocked")).thenReturn(2L);
    }

    @Test
    void returnsAiBudgetAndSourceCountsWhenPresent() {
        Document budgetDoc = new Document("day", "2026-11-25")
                .append("total_cost_usd", 2.34)
                .append("budget_limit_usd", 10.0)
                .append("circuit_open", true);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_daily")))
                .thenReturn(budgetDoc);
        when(mongoTemplate.count(any(Query.class), eq("sources")))
                .thenReturn(26L)
                .thenReturn(3L);

        AdminOverviewResponse overview = service.getOverview();

        assertThat(overview.usersTotal()).isEqualTo(10L);
        assertThat(overview.passedEventsTotal()).isEqualTo(30L);
        assertThat(overview.aiBudgetUsedUsd()).isEqualTo(2.34);
        assertThat(overview.aiBudgetLimitUsd()).isEqualTo(10.0);
        assertThat(overview.aiCircuitOpen()).isTrue();
        assertThat(overview.sourcesEnabledTotal()).isEqualTo(26L);
        assertThat(overview.sourcesOpenCircuitTotal()).isEqualTo(3L);
    }

    @Test
    void safelyDefaultsBudgetAndSourceCountsWhenCollectionsEmpty() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_daily")))
                .thenReturn(null);
        when(mongoTemplate.count(any(Query.class), eq("sources"))).thenReturn(0L);

        AdminOverviewResponse overview = service.getOverview();

        assertThat(overview.aiBudgetUsedUsd()).isEqualTo(0.0);
        assertThat(overview.aiBudgetLimitUsd()).isEqualTo(5.0);
        assertThat(overview.aiCircuitOpen()).isFalse();
        assertThat(overview.sourcesEnabledTotal()).isEqualTo(0L);
        assertThat(overview.sourcesOpenCircuitTotal()).isEqualTo(0L);
    }
}
