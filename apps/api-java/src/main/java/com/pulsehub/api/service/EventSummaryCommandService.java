package com.pulsehub.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.SummaryRequestResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.SummaryStatus;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.messaging.SummaryStreamPublisher;
import com.pulsehub.api.repository.EventClusterRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Validates safety invariants and dispatches on-demand Stage-2 synthesis jobs
 * to {@code pulse:summary_requests}.
 */
@Service
public class EventSummaryCommandService {

    private final EventClusterRepository eventClusterRepository;
    private final MongoTemplate mongoTemplate;
    private final SummaryStreamPublisher summaryStreamPublisher;
    private final ObjectMapper objectMapper;

    public EventSummaryCommandService(
            EventClusterRepository eventClusterRepository,
            MongoTemplate mongoTemplate,
            SummaryStreamPublisher summaryStreamPublisher,
            ObjectMapper objectMapper
    ) {
        this.eventClusterRepository = eventClusterRepository;
        this.mongoTemplate = mongoTemplate;
        this.summaryStreamPublisher = summaryStreamPublisher;
        this.objectMapper = objectMapper;
    }

    public SummaryRequestResponse requestSummary(String clusterId, String traceId) {
        EventClusterDocument cluster = eventClusterRepository.findByClusterId(clusterId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.EVENT_NOT_FOUND));

        if (!SafetyStatus.isPassed(cluster.safetyStatus())) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }

        String currentStatus = SummaryStatus.normalize(cluster.summaryStatus());
        if (SummaryStatus.BLOCKED.getValue().equals(currentStatus)) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }

        if (SummaryStatus.READY.getValue().equals(currentStatus)
                || SummaryStatus.GENERATING.getValue().equals(currentStatus)) {
            return new SummaryRequestResponse(cluster.clusterId(), currentStatus, false);
        }

        String trigger = SummaryStatus.FAILED.getValue().equals(currentStatus)
                ? "manual_retry"
                : "manual_request";

        String payloadJson = encodePayload(cluster.clusterId(), cluster.channelKey(), trigger);
        StreamEnvelope envelope = StreamEnvelope.summaryRequested(traceId, payloadJson);
        summaryStreamPublisher.publishSummaryRequest(envelope);

        mongoTemplate.updateFirst(
                Query.query(Criteria.where("cluster_id").is(cluster.clusterId())
                        .and("safety_status").is(SafetyStatus.PASSED.getValue())),
                new Update()
                        .set("summary_status", SummaryStatus.GENERATING.getValue())
                        .set("updated_at", Instant.now()),
                EventClusterDocument.class
        );

        return new SummaryRequestResponse(cluster.clusterId(), SummaryStatus.GENERATING.getValue(), true);
    }

    private String encodePayload(String clusterId, String channelKey, String trigger) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cluster_id", clusterId);
        payload.put("channel_key", channelKey != null ? channelKey : "");
        payload.put("priority", "high");
        payload.put("trigger", trigger);
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new PulseHubException(ErrorCode.INTERNAL_ERROR, "failed to serialize summary request payload");
        }
    }
}
