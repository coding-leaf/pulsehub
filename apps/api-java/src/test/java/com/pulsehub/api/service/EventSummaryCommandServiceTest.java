package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.SummaryRequestResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.messaging.SummaryStreamPublisher;
import com.pulsehub.api.repository.EventClusterRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.connection.stream.RecordId;

class EventSummaryCommandServiceTest {

    private EventClusterRepository clusterRepository;
    private MongoTemplate mongoTemplate;
    private SummaryStreamPublisher streamPublisher;
    private ObjectMapper objectMapper;
    private EventSummaryCommandService service;

    @BeforeEach
    void setUp() {
        clusterRepository = mock(EventClusterRepository.class);
        mongoTemplate = mock(MongoTemplate.class);
        streamPublisher = mock(SummaryStreamPublisher.class);
        objectMapper = new ObjectMapper();
        service = new EventSummaryCommandService(clusterRepository, mongoTemplate, streamPublisher, objectMapper);
    }

    @Test
    void requestSummaryPublishesValidEnvelopeAndPersistsGeneratingWhenPending() throws Exception {
        EventClusterDocument cluster = cluster("evt_10", "passed", "pending");
        when(clusterRepository.findByClusterId("evt_10")).thenReturn(Optional.of(cluster));
        when(streamPublisher.publishSummaryRequest(any()))
                .thenReturn(RecordId.of("1-0"));

        SummaryRequestResponse resp = service.requestSummary("evt_10", "tr_abc");

        assertThat(resp.clusterId()).isEqualTo("evt_10");
        assertThat(resp.summaryStatus()).isEqualTo("generating");
        assertThat(resp.accepted()).isTrue();

        ArgumentCaptor<StreamEnvelope> captor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(streamPublisher).publishSummaryRequest(captor.capture());

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).updateFirst(queryCaptor.capture(), updateCaptor.capture(), eq(EventClusterDocument.class));
        assertThat(queryCaptor.getValue().getQueryObject().toJson()).contains("\"cluster_id\": \"evt_10\"");
        assertThat(queryCaptor.getValue().getQueryObject().toJson()).contains("\"safety_status\": \"passed\"");
        org.bson.Document setDoc = updateCaptor.getValue().getUpdateObject().get("$set", org.bson.Document.class);
        assertThat(setDoc).isNotNull();
        assertThat(setDoc.getString("summary_status")).isEqualTo("generating");
        assertThat(setDoc.get("updated_at")).isInstanceOf(Instant.class);

        StreamEnvelope envelope = captor.getValue();
        assertThat(envelope.schemaVersion()).isEqualTo("1.0");
        assertThat(envelope.eventType()).isEqualTo("summary.requested");
        assertThat(envelope.producer()).isEqualTo("api-java");
        assertThat(envelope.traceId()).isEqualTo("tr_abc");
        assertThat(envelope.eventId()).startsWith("evt_msg_");

        JsonNode payload = objectMapper.readTree(envelope.payload());
        assertThat(payload.get("cluster_id").asText()).isEqualTo("evt_10");
        assertThat(payload.get("channel_key").asText()).isEqualTo("ai_tech");
        assertThat(payload.get("priority").asText()).isEqualTo("high");
        assertThat(payload.get("trigger").asText()).isEqualTo("manual_request");
    }

    @Test
    void requestSummaryRetriesFailedClusterAndPersistsGenerating() throws Exception {
        EventClusterDocument cluster = cluster("evt_fail", "passed", "failed");
        when(clusterRepository.findByClusterId("evt_fail")).thenReturn(Optional.of(cluster));
        when(streamPublisher.publishSummaryRequest(any())).thenReturn(RecordId.of("2-0"));

        SummaryRequestResponse resp = service.requestSummary("evt_fail", "tr_retry");

        assertThat(resp.clusterId()).isEqualTo("evt_fail");
        assertThat(resp.summaryStatus()).isEqualTo("generating");
        assertThat(resp.accepted()).isTrue();

        ArgumentCaptor<StreamEnvelope> captor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(streamPublisher).publishSummaryRequest(captor.capture());
        JsonNode payload = objectMapper.readTree(captor.getValue().payload());
        assertThat(payload.get("trigger").asText()).isEqualTo("manual_retry");

        verify(mongoTemplate).updateFirst(any(Query.class), any(Update.class), eq(EventClusterDocument.class));
    }

    @Test
    void requestSummaryIsIdempotentWhenReadyOrGenerating() {
        when(clusterRepository.findByClusterId("evt_ready"))
                .thenReturn(Optional.of(cluster("evt_ready", "passed", "ready")));
        when(clusterRepository.findByClusterId("evt_gen"))
                .thenReturn(Optional.of(cluster("evt_gen", "passed", "generating")));

        SummaryRequestResponse readyResp = service.requestSummary("evt_ready", "tr_1");
        SummaryRequestResponse genResp = service.requestSummary("evt_gen", "tr_2");

        assertThat(readyResp.accepted()).isFalse();
        assertThat(readyResp.summaryStatus()).isEqualTo("ready");
        assertThat(genResp.accepted()).isFalse();
        assertThat(genResp.summaryStatus()).isEqualTo("generating");
        verifyNoInteractions(streamPublisher);
        verifyNoInteractions(mongoTemplate);
    }

    @Test
    void requestSummaryRejectsBlockedClusterWith404() {
        when(clusterRepository.findByClusterId("evt_blk"))
                .thenReturn(Optional.of(cluster("evt_blk", "blocked", "blocked")));

        assertThatThrownBy(() -> service.requestSummary("evt_blk", "tr_blk"))
                .isInstanceOf(PulseHubException.class)
                .extracting(ex -> ((PulseHubException) ex).getErrorCode())
                .isEqualTo(ErrorCode.EVENT_NOT_FOUND);

        verifyNoInteractions(streamPublisher);
        verifyNoInteractions(mongoTemplate);
    }

    private static EventClusterDocument cluster(String id, String safety, String summary) {
        Instant now = Instant.parse("2026-11-25T10:00:00Z");
        return new EventClusterDocument(
                "mongo_" + id, id, "ai_tech", "Title", null,
                2, 2, List.of("ithome", "qbitai"), List.of("IT之家", "量子位"),
                List.of("a1", "a2"), List.of(), 75.0,
                safety, "", summary, now, now, now, "0.2"
        );
    }
}
