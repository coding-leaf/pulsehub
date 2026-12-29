package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.RelatedEventsResponse;
import com.pulsehub.api.api.dto.RelatedEventsResponse.RelatedEventItem;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.service.EventCohesionScorer.CandidateFeatures;
import com.pulsehub.api.service.EventCohesionScorer.CandidateInput;
import com.pulsehub.api.service.EventCohesionScorer.PairScore;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Computes related events by delegating pairwise vector/keyword scoring to
 * {@link EventCohesionScorer}. Strictly Fail-Closed and rejects pure same-channel matches.
 */
@Service
public class RelatedEventService {

    private static final int DEFAULT_LIMIT = 6;
    private static final int MAX_LIMIT = 20;
    private static final int CANDIDATE_DAYS = 7;
    private static final int MAX_CANDIDATES = 100;

    private final MongoTemplate mongoTemplate;
    private final EventClusterRepository eventClusterRepository;
    private final EventRepository eventRepository;
    private final ComplianceLexiconService complianceLexiconService;

    @Autowired
    public RelatedEventService(
            MongoTemplate mongoTemplate,
            EventClusterRepository eventClusterRepository,
            EventRepository eventRepository,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider
    ) {
        this(
                mongoTemplate,
                eventClusterRepository,
                eventRepository,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null
        );
    }

    public RelatedEventService(
            MongoTemplate mongoTemplate,
            EventClusterRepository eventClusterRepository,
            EventRepository eventRepository,
            ComplianceLexiconService complianceLexiconService
    ) {
        this.mongoTemplate = mongoTemplate;
        this.eventClusterRepository = eventClusterRepository;
        this.eventRepository = eventRepository;
        this.complianceLexiconService = complianceLexiconService;
    }

    public RelatedEventsResponse findRelatedEvents(String eventId, int requestedLimit) {
        int limit = requestedLimit <= 0 ? DEFAULT_LIMIT : Math.min(requestedLimit, MAX_LIMIT);
        DynamicRulesSnapshot rules = complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;

        EventClusterDocument targetCluster = eventClusterRepository.findByClusterId(eventId).orElse(null);
        EventDocument targetEvent = eventRepository.findByEventIdAndSafetyStatus(eventId, SafetyStatus.PASSED.getValue())
                .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                .orElse(null);

        if (targetCluster != null && !SafetyStatus.isPassed(targetCluster.safetyStatus())) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }
        if (targetCluster == null && targetEvent == null) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }
        String targetClusterId = targetCluster != null ? targetCluster.clusterId() : targetEvent.clusterId();
        String targetChannel = targetCluster != null ? targetCluster.channelKey() : targetEvent.channelKey();
        String targetTitle = targetEvent != null && targetEvent.title() != null && !targetEvent.title().isBlank()
                ? targetEvent.title()
                : (targetCluster != null ? targetCluster.representativeTitle() : "");
        String targetSummary = targetEvent != null && targetEvent.summaryLead() != null
                ? targetEvent.summaryLead()
                : "";
        if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, targetTitle, targetSummary)) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }

        List<Double> targetVector = targetCluster != null ? targetCluster.centroidVector() : null;
        CandidateFeatures targetFeatures = EventCohesionScorer.featuresOf(new CandidateInput(
                targetClusterId,
                targetChannel,
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(targetTitle),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(targetSummary),
                targetVector,
                targetEvent
        ));

        Instant cutoff = Instant.now().minus(CANDIDATE_DAYS, ChronoUnit.DAYS);
        Query query = Query.query(Criteria.where("safety_status").is(SafetyStatus.PASSED.getValue())
                        .and("cluster_id").ne(targetClusterId)
                        .and("last_active_at").gte(cutoff))
                .with(Sort.by(Sort.Order.desc("heat_score")))
                .limit(MAX_CANDIDATES);
        List<EventClusterDocument> candidates = mongoTemplate.find(query, EventClusterDocument.class);
        if (candidates == null || candidates.isEmpty()) {
            return new RelatedEventsResponse(List.of());
        }

        List<String> candidateClusterIds = candidates.stream()
                .map(EventClusterDocument::clusterId)
                .toList();
        Map<String, EventDocument> eventsByClusterId = eventRepository
                .findByClusterIdInAndSafetyStatus(candidateClusterIds, SafetyStatus.PASSED.getValue())
                .stream()
                .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                .collect(Collectors.toMap(EventDocument::clusterId, Function.identity(), (a, b) -> a));

        List<RelatedEventItem> scored = new ArrayList<>();
        for (EventClusterDocument candidate : candidates) {
            if (!SafetyStatus.isPassed(candidate.safetyStatus())) {
                continue;
            }
            EventDocument candEvent = eventsByClusterId.get(candidate.clusterId());
            String title = candEvent != null && candEvent.title() != null && !candEvent.title().isBlank()
                    ? candEvent.title()
                    : candidate.representativeTitle();
            String summaryLead = candEvent != null ? candEvent.summaryLead() : null;
            if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                    rules, title, summaryLead, candidate.representativeTitle())) {
                continue;
            }

            CandidateFeatures candFeatures = EventCohesionScorer.featuresOf(new CandidateInput(
                    candidate.clusterId(),
                    candidate.channelKey(),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(title),
                    summaryLead != null ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(summaryLead) : null,
                    candidate.centroidVector(),
                    candEvent
            ));
            PairScore pair = EventCohesionScorer.scorePair(targetFeatures, candFeatures);
            if (!pair.related()) {
                continue;
            }

            int sourceCount = candEvent != null && candEvent.distinctSources() > 0
                    ? candEvent.distinctSources()
                    : candidate.distinctSources();
            Instant updatedAt = candEvent != null && candEvent.updatedAt() != null
                    ? candEvent.updatedAt()
                    : (candidate.updatedAt() != null ? candidate.updatedAt() : candidate.lastActiveAt());

            scored.add(new RelatedEventItem(
                    candidate.clusterId(),
                    candidate.clusterId(),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(title),
                    summaryLead != null ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(summaryLead) : null,
                    candidate.channelKey(),
                    candidate.heatScore(),
                    sourceCount,
                    updatedAt,
                    pair.similarity(),
                    pair.reason()
            ));
        }

        scored.sort(Comparator
                .comparingDouble(RelatedEventItem::similarityScore)
                .thenComparingDouble(RelatedEventItem::heatScore)
                .reversed());
        return new RelatedEventsResponse(scored.size() > limit ? scored.subList(0, limit) : scored);
    }

    static Double cosineSimilarity(List<Double> a, List<Double> b) {
        return EventCohesionScorer.cosineSimilarity(a, b);
    }
}
