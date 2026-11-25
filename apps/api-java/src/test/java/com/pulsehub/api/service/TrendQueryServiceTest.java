package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pulsehub.api.api.dto.EventTrendResponse;
import com.pulsehub.api.api.dto.TrendOverviewResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class TrendQueryServiceTest {

    private MongoTemplate mongoTemplate;
    private EventClusterRepository eventClusterRepository;
    private EventRepository eventRepository;
    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private ObjectMapper objectMapper;
    private TrendQueryService service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        mongoTemplate = mock(MongoTemplate.class);
        eventClusterRepository = mock(EventClusterRepository.class);
        eventRepository = mock(EventRepository.class);
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        service = new TrendQueryService(
                mongoTemplate,
                eventClusterRepository,
                eventRepository,
                redisTemplate,
                objectMapper
        );
    }

    @Test
    void getOverviewReturnsCachedRedisPayloadWhenDaysIs7() {
        String cachedJson = """
                {
                  "channel_key": "all",
                  "days": 7,
                  "series": [
                    { "bucket": "2026-11-25", "event_count": 5, "article_count": 19, "avg_heat": 74.5, "max_heat": 92.0 }
                  ],
                  "hot_keywords": [
                    { "keyword": "DeepSeek", "count": 4, "burst_ratio": 2.5, "channel_key": "ai_tech", "sample_event_id": "evt_1" }
                  ],
                  "active_sources_count": 26,
                  "total_passed_events": 15,
                  "updated_at": "2026-11-25T15:00:00Z"
                }
                """;
        when(valueOps.get("pulse:cache:hot:all")).thenReturn(cachedJson);

        TrendOverviewResponse response = service.getOverview(null, 7);

        assertThat(response.channelKey()).isEqualTo("all");
        assertThat(response.series()).hasSize(1);
        assertThat(response.series().get(0).eventCount()).isEqualTo(5);
        assertThat(response.hotKeywords()).hasSize(1);
        assertThat(response.hotKeywords().get(0).keyword()).isEqualTo("DeepSeek");
        assertThat(response.activeSourcesCount()).isEqualTo(26L);
        verifyNoInteractions(mongoTemplate);
    }

    @Test
    void getOverviewFallsBackToMongoPassedEventsOnCacheMissAndFiltersStopwords() {
        when(valueOps.get("pulse:cache:hot:ai_tech")).thenReturn(null);

        Instant now = Instant.now();
        Instant yesterday = now.minus(2, ChronoUnit.DAYS);
        EventDocument passed1 = passedEvent("evt_1", "ai_tech", "DeepSeek 发布大模型，公司宣布开源推理", 3, 90.0, now);
        EventDocument passed2 = passedEvent("evt_2", "ai_tech", "DeepSeek 推理模型性能实测，多家媒体报道", 5, 80.0, yesterday);

        when(mongoTemplate.find(any(Query.class), eq(EventDocument.class)))
                .thenReturn(List.of(passed1, passed2));
        when(mongoTemplate.count(any(Query.class), eq("sources"))).thenReturn(26L);
        when(mongoTemplate.count(any(Query.class), eq(EventDocument.class))).thenReturn(12L);

        TrendOverviewResponse response = service.getOverview("ai_tech", 7);

        assertThat(response.channelKey()).isEqualTo("ai_tech");
        assertThat(response.days()).isEqualTo(7);
        assertThat(response.activeSourcesCount()).isEqualTo(26L);
        assertThat(response.totalPassedEvents()).isEqualTo(12L);
        assertThat(response.series().size()).isGreaterThanOrEqualTo(7);
        assertThat(response.series().stream().mapToInt(p -> p.eventCount()).sum()).isEqualTo(2);
        assertThat(response.hotKeywords())
                .extracting(k -> k.keyword())
                .contains("DeepSeek")
                .doesNotContain("发布", "宣布", "公司", "报道", "媒体");

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).find(queryCaptor.capture(), eq(EventDocument.class));
        String queryStr = queryCaptor.getValue().getQueryObject().toString();
        assertThat(queryStr).contains("safety_status=passed");
        assertThat(queryStr).contains("channel_key=ai_tech");
    }

    @Test
    void getOverviewRejectsInvalidDaysRange() {
        assertThatThrownBy(() -> service.getOverview("all", 0))
                .isInstanceOf(PulseHubException.class)
                .extracting(ex -> ((PulseHubException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> service.getOverview("all", 31))
                .isInstanceOf(PulseHubException.class)
                .extracting(ex -> ((PulseHubException) ex).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void getEventTrendRejectsPendingAndBlockedEventsFailClosed() {
        EventClusterDocument pending = cluster("evt_pending", "pending", "未审核秘密标题");
        when(eventClusterRepository.findByClusterId("evt_pending")).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> service.getEventTrend("evt_pending", 7))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> {
                    PulseHubException pEx = (PulseHubException) ex;
                    assertThat(pEx.getErrorCode()).isEqualTo(ErrorCode.EVENT_NOT_FOUND);
                    assertThat(pEx.getMessage()).doesNotContain("未审核秘密标题");
                });

        EventClusterDocument blocked = cluster("evt_blocked", "blocked", "已拦截违规标题");
        when(eventClusterRepository.findByClusterId("evt_blocked")).thenReturn(Optional.of(blocked));

        assertThatThrownBy(() -> service.getEventTrend("evt_blocked", 7))
                .isInstanceOf(PulseHubException.class)
                .extracting(ex -> ((PulseHubException) ex).getErrorCode())
                .isEqualTo(ErrorCode.EVENT_NOT_FOUND);

        verifyNoInteractions(mongoTemplate);
        verifyNoInteractions(eventRepository);
    }

    @Test
    void getEventTrendReturnsHeatTimeseriesAndFallsBackWhenEmpty() {
        Instant t1 = Instant.parse("2026-11-25T08:00:00Z");
        Instant t2 = Instant.parse("2026-11-25T10:00:00Z");
        EventDocument passed = passedEvent("evt_ok", "ai_tech", "通过审核事件", 4, 88.5, t2);
        when(eventClusterRepository.findByClusterId("evt_ok")).thenReturn(Optional.empty());
        when(eventRepository.findByEventIdAndSafetyStatus("evt_ok", "passed")).thenReturn(Optional.of(passed));

        Document p1 = new Document("ts", Date.from(t1))
                .append("heat_score", 68.0)
                .append("article_velocity", 2)
                .append("source_diversity", 2);
        Document p2 = new Document("ts", Date.from(t2))
                .append("heat_score", 88.5)
                .append("article_velocity", 4)
                .append("source_diversity", 3);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("heat_timeseries")))
                .thenReturn(List.of(p1, p2));

        EventTrendResponse trend = service.getEventTrend("evt_ok", 7);

        assertThat(trend.eventId()).isEqualTo("evt_ok");
        assertThat(trend.channelKey()).isEqualTo("ai_tech");
        assertThat(trend.points()).hasSize(2);
        assertThat(trend.points().get(0).heatScore()).isEqualTo(68.0);
        assertThat(trend.points().get(1).sourceDiversity()).isEqualTo(3);

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("heat_timeseries")))
                .thenReturn(List.of());

        EventTrendResponse fallbackTrend = service.getEventTrend("evt_ok", 7);
        assertThat(fallbackTrend.points()).hasSize(1);
        assertThat(fallbackTrend.points().get(0).heatScore()).isEqualTo(88.5);
    }

    private static EventDocument passedEvent(
            String id,
            String channelKey,
            String title,
            int articleCount,
            double heatScore,
            Instant updatedAt
    ) {
        return new EventDocument(
                "mongo_" + id, id, id, channelKey, title, "导语", null,
                List.of(), List.of(), List.of(), List.of(),
                List.of("IT之家"), articleCount, 2,
                "passed", true, heatScore, updatedAt, updatedAt, "0.4"
        );
    }

    private static EventClusterDocument cluster(String clusterId, String safetyStatus, String title) {
        Instant now = Instant.parse("2026-11-25T10:00:00Z");
        return new EventClusterDocument(
                "id_" + clusterId, clusterId, "ai_tech", title, null,
                2, 2, List.of("ithome"), List.of("IT之家"),
                List.of("a1", "a2"), List.of(), 75.0,
                safetyStatus, "", "pending", now, now, now, "0.4"
        );
    }
}
