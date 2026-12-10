package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.AdminOverviewResponse;
import com.pulsehub.api.messaging.StreamTopics;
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
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class AdminOverviewServiceTest {

    private UserRepository userRepository;
    private RadarRuleRepository radarRuleRepository;
    private DeliveryLogRepository deliveryLogRepository;
    private EventRepository eventRepository;
    private EventClusterRepository eventClusterRepository;
    private MongoTemplate mongoTemplate;
    private StringRedisTemplate redisTemplate;
    private StreamOperations<String, Object, Object> streamOps;
    private AdminOverviewService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        userRepository = mock(UserRepository.class);
        radarRuleRepository = mock(RadarRuleRepository.class);
        deliveryLogRepository = mock(DeliveryLogRepository.class);
        eventRepository = mock(EventRepository.class);
        eventClusterRepository = mock(EventClusterRepository.class);
        mongoTemplate = mock(MongoTemplate.class);
        redisTemplate = mock(StringRedisTemplate.class);
        streamOps = mock(StreamOperations.class);
        when(redisTemplate.opsForStream()).thenReturn(streamOps);
        service = new AdminOverviewService(
                userRepository,
                radarRuleRepository,
                deliveryLogRepository,
                eventRepository,
                eventClusterRepository,
                mongoTemplate,
                redisTemplate
        );

        when(userRepository.count()).thenReturn(10L);
        when(radarRuleRepository.countByEnabledTrue()).thenReturn(5L);
        when(deliveryLogRepository.countByStatusAndCreatedAtGreaterThanEqual(eq("sent"), any())).thenReturn(20L);
        when(eventRepository.countBySafetyStatus("passed")).thenReturn(30L);
        when(eventClusterRepository.countBySafetyStatus("blocked")).thenReturn(2L);
    }

    @Test
    void returnsAiBudgetSourceDlqAndFailedRunCountsWhenPresent() {
        Document budgetDoc = new Document("day", "2026-11-25")
                .append("total_cost_usd", 2.34)
                .append("budget_limit_usd", 10.0)
                .append("circuit_open", true);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_daily")))
                .thenReturn(budgetDoc);
        when(mongoTemplate.count(any(Query.class), eq("sources")))
                .thenReturn(26L)
                .thenReturn(3L);
        when(mongoTemplate.count(any(Query.class), eq("pipeline_runs")))
                .thenReturn(2L);
        when(streamOps.size(StreamTopics.DLQ)).thenReturn(4L);

        AdminOverviewResponse overview = service.getOverview();

        assertThat(overview.usersTotal()).isEqualTo(10L);
        assertThat(overview.passedEventsTotal()).isEqualTo(30L);
        assertThat(overview.aiBudgetUsedUsd()).isEqualTo(2.34);
        assertThat(overview.aiBudgetLimitUsd()).isEqualTo(10.0);
        assertThat(overview.aiCircuitOpen()).isTrue();
        assertThat(overview.sourcesEnabledTotal()).isEqualTo(26L);
        assertThat(overview.sourcesOpenCircuitTotal()).isEqualTo(3L);
        assertThat(overview.dlqCount()).isEqualTo(4L);
        assertThat(overview.recentRunsFailed24h()).isEqualTo(2L);
    }

    @Test
    void safelyDefaultsBudgetSourceDlqAndFailedRunCountsWhenEmptyOrRedisUnavailable() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_daily")))
                .thenReturn(null);
        when(mongoTemplate.count(any(Query.class), eq("sources"))).thenReturn(0L);
        when(mongoTemplate.count(any(Query.class), eq("pipeline_runs"))).thenReturn(0L);
        when(streamOps.size(StreamTopics.DLQ)).thenThrow(new RuntimeException("redis down"));

        AdminOverviewResponse overview = service.getOverview();

        assertThat(overview.aiBudgetUsedUsd()).isEqualTo(0.0);
        assertThat(overview.aiBudgetLimitUsd()).isEqualTo(5.0);
        assertThat(overview.aiCircuitOpen()).isFalse();
        assertThat(overview.sourcesEnabledTotal()).isEqualTo(0L);
        assertThat(overview.sourcesOpenCircuitTotal()).isEqualTo(0L);
        assertThat(overview.dlqCount()).isEqualTo(0L);
        assertThat(overview.recentRunsFailed24h()).isEqualTo(0L);
        assertThat(overview.aiTokensUsedToday()).isZero();
        assertThat(overview.aiTokenLimitToday()).isEqualTo(2_000_000L);
        assertThat(overview.aiEmergencyStop()).isFalse();
    }

    @Test
    void readsDynamicBudgetConfigAndTokensUsedTodayWhenConfigExists() {
        Document configDoc = new Document("_id", "global")
                .append("daily_budget_usd", 15.0)
                .append("daily_token_limit", 4_500_000L)
                .append("emergency_stop", true);
        Document budgetDoc = new Document("day", "2026-11-27")
                .append("total_cost_usd", 1.5)
                .append("total_tokens", 123_456L)
                .append("budget_limit_usd", 5.0)
                .append("circuit_open", false);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_config")))
                .thenReturn(configDoc);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_daily")))
                .thenReturn(budgetDoc);
        when(mongoTemplate.count(any(Query.class), eq("sources"))).thenReturn(0L);
        when(mongoTemplate.count(any(Query.class), eq("pipeline_runs"))).thenReturn(0L);
        when(streamOps.size(StreamTopics.DLQ)).thenReturn(0L);

        AdminOverviewResponse overview = service.getOverview();

        assertThat(overview.aiBudgetLimitUsd()).isEqualTo(15.0);
        assertThat(overview.aiTokensUsedToday()).isEqualTo(123_456L);
        assertThat(overview.aiTokenLimitToday()).isEqualTo(4_500_000L);
        assertThat(overview.aiEmergencyStop()).isTrue();
    }
}
