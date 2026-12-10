package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.EventPageResponse;
import com.pulsehub.api.api.dto.EventQuery;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

class EventQueryServiceTest {

    private MongoTemplate mongoTemplate;
    private EventClusterRepository eventClusterRepository;
    private EventRepository eventRepository;
    private EventQueryService service;

    @BeforeEach
    void setUp() {
        mongoTemplate = mock(MongoTemplate.class);
        eventClusterRepository = mock(EventClusterRepository.class);
        eventRepository = mock(EventRepository.class);
        service = new EventQueryService(mongoTemplate, eventClusterRepository, eventRepository);
    }

    @Test
    void listEventsAlwaysEnforcesPassedSafetyStatusAndBatchFetchesEvents() {
        EventClusterDocument readyCluster = cluster("evt_1", "passed", "ready", "簇代表标题1");
        EventClusterDocument pendingCluster = cluster("evt_2", "passed", "pending", "簇代表标题2");

        when(mongoTemplate.find(any(Query.class), eq(org.bson.Document.class), eq("events")))
                .thenReturn(List.of(new org.bson.Document("cluster_id", "evt_ready")));
        when(mongoTemplate.count(any(Query.class), eq(EventClusterDocument.class))).thenReturn(2L);
        when(mongoTemplate.find(any(Query.class), eq(EventClusterDocument.class)))
                .thenReturn(List.of(readyCluster, pendingCluster));

        EventDocument readyEvent = new EventDocument(
                "mongo_1", "evt_1", "evt_1", "ai_tech",
                "结构化综述标题1", "客观导语1",
                "https://img.example.com/event-cover.jpg",
                List.of(), List.of(), List.of(), List.of(),
                List.of("IT之家", "量子位"), 4, 2,
                "passed", true, 92.0,
                Instant.parse("2026-11-25T08:00:00Z"),
                Instant.parse("2026-11-25T10:00:00Z"),
                "0.2"
        );
        when(eventRepository.findByClusterIdInAndSafetyStatus(List.of("evt_1", "evt_2"), "passed"))
                .thenReturn(List.of(readyEvent));

        EventPageResponse page = service.listEvents(new EventQuery("ai_tech", "C++ [AI]?", "heat", 1, 20));

        assertThat(page.total()).isEqualTo(2L);
        assertThat(page.items()).hasSize(2);
        assertThat(page.items().get(0).title()).isEqualTo("结构化综述标题1");
        assertThat(page.items().get(0).summaryLead()).isEqualTo("客观导语1");
        assertThat(page.items().get(0).coverImageUrl()).isEqualTo("https://img.example.com/event-cover.jpg");
        assertThat(page.items().get(1).title()).isEqualTo("簇代表标题2");
        assertThat(page.items().get(1).summaryLead()).isNull();
        assertThat(page.items().get(1).coverImageUrl()).isEqualTo("https://img.example.com/cluster-evt_2.jpg");
        assertThat(page.items().get(1).summaryStatus()).isEqualTo("pending");

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).count(queryCaptor.capture(), eq(EventClusterDocument.class));
        String queryJson = queryCaptor.getValue().getQueryObject().toJson();
        assertThat(queryJson).contains("\"safety_status\": \"passed\"");
        assertThat(queryJson).contains("\"channel_key\": \"ai_tech\"");

        // Single $in batch lookup, zero N+1
        verify(eventRepository, times(1))
                .findByClusterIdInAndSafetyStatus(List.of("evt_1", "evt_2"), "passed");
    }

    @Test
    void getEventDetailRejectsBlockedOrPendingClusterWithoutLeakingTitle() {
        EventClusterDocument blocked = cluster("evt_blocked", "blocked", "blocked", "机密拦截标题不应泄露");
        when(eventClusterRepository.findByClusterId("evt_blocked")).thenReturn(Optional.of(blocked));

        assertThatThrownBy(() -> service.getEventDetail("evt_blocked"))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> {
                    PulseHubException pEx = (PulseHubException) ex;
                    assertThat(pEx.getErrorCode()).isEqualTo(ErrorCode.EVENT_NOT_FOUND);
                    assertThat(pEx.getMessage()).doesNotContain("机密拦截标题不应泄露");
                });

        verifyNoInteractions(eventRepository);

        EventClusterDocument pending = cluster("evt_pending_gate", "pending", "pending", "未审核标题");
        when(eventClusterRepository.findByClusterId("evt_pending_gate")).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> service.getEventDetail("evt_pending_gate"))
                .isInstanceOf(PulseHubException.class)
                .extracting(ex -> ((PulseHubException) ex).getErrorCode())
                .isEqualTo(ErrorCode.EVENT_NOT_FOUND);
    }

    @Test
    void getEventDetailFallsBackToPassedClusterWhenSummaryPending() {
        EventClusterDocument passedPending = cluster("evt_3", "passed", "pending", "待综述事件标题");
        when(eventClusterRepository.findByClusterId("evt_3")).thenReturn(Optional.of(passedPending));
        when(eventRepository.findByEventIdAndSafetyStatus("evt_3", "passed")).thenReturn(Optional.empty());

        EventDetailResponse detail = service.getEventDetail("evt_3");

        assertThat(detail.eventId()).isEqualTo("evt_3");
        assertThat(detail.title()).isEqualTo("待综述事件标题");
        assertThat(detail.coverImageUrl()).isEqualTo("https://img.example.com/cluster-evt_3.jpg");
        assertThat(detail.summaryStatus()).isEqualTo("pending");
        assertThat(detail.citations()).isEmpty();
    }

    @Test
    void getEventDetailFallsBackToClusterCoverImageWhenEventCoverMissing() {
        EventClusterDocument passedCluster = cluster("evt_4", "passed", "ready", "集群标题");
        EventDocument eventWithoutCover = new EventDocument(
                "mongo_4", "evt_4", "evt_4", "ai_tech",
                "事件标题", "客观导语",
                null,
                List.of(), List.of(), List.of(), List.of(),
                List.of("IT之家"), 2, 1,
                "passed", true, 85.0,
                Instant.parse("2026-11-25T08:00:00Z"),
                Instant.parse("2026-11-25T10:00:00Z"),
                "0.4"
        );
        when(eventClusterRepository.findByClusterId("evt_4")).thenReturn(Optional.of(passedCluster));
        when(eventRepository.findByEventIdAndSafetyStatus("evt_4", "passed")).thenReturn(Optional.of(eventWithoutCover));

        EventDetailResponse detail = service.getEventDetail("evt_4");

        assertThat(detail.coverImageUrl()).isEqualTo("https://img.example.com/cluster-evt_4.jpg");
    }

    @Test
    void getEventDetailPropagatesCitationEventIdWithClusterAndParentFallback() {
        EventClusterDocument passedCluster = cluster("evt_5", "passed", "ready", "集群标题");
        EventDocument event = new EventDocument(
                "mongo_5", "evt_5", "evt_5", "ai_tech",
                "事件标题", "客观导语", null,
                List.of(), List.of(), List.of(),
                List.of(
                        new EventDocument.Citation("A1-S1", "art_1", "https://example.com/1", "IT之家", "标题1", "摘录1", "evt_explicit"),
                        new EventDocument.Citation("A2-S1", "art_2", "https://example.com/2", "量子位", "标题2", "摘录2", null, "evt_from_cluster"),
                        new EventDocument.Citation("A3-S1", "art_3", "https://example.com/3", "36氪", "标题3", "摘录3")
                ),
                List.of("IT之家"), 3, 3,
                "passed", true, 85.0,
                Instant.parse("2026-11-25T08:00:00Z"),
                Instant.parse("2026-11-25T10:00:00Z"),
                "0.4"
        );
        when(eventClusterRepository.findByClusterId("evt_5")).thenReturn(Optional.of(passedCluster));
        when(eventRepository.findByEventIdAndSafetyStatus("evt_5", "passed")).thenReturn(Optional.of(event));

        EventDetailResponse detail = service.getEventDetail("evt_5");

        assertThat(detail.citations()).hasSize(3);
        assertThat(detail.citations().get(0).eventId()).isEqualTo("evt_explicit");
        assertThat(detail.citations().get(1).eventId()).isEqualTo("evt_from_cluster");
        assertThat(detail.citations().get(2).eventId()).isEqualTo("evt_5");
    }

    private static EventClusterDocument cluster(
            String clusterId,
            String safetyStatus,
            String summaryStatus,
            String title
    ) {
        Instant now = Instant.parse("2026-11-25T10:00:00Z");
        return new EventClusterDocument(
                "id_" + clusterId,
                clusterId,
                "ai_tech",
                title,
                "https://img.example.com/cluster-" + clusterId + ".jpg",
                2,
                2,
                List.of("ithome", "qbitai"),
                List.of("IT之家", "量子位"),
                List.of("art_1", "art_2"),
                List.of(),
                80.0,
                safetyStatus,
                "",
                summaryStatus,
                now,
                now,
                now,
                "0.2"
        );
    }
}
