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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
 * Computes related events using centroid vector cosine similarity when available,
 * falling back to shared channel and lexical keyword overlap. Strictly Fail-Closed.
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
        Set<String> targetTokens = extractTokens(targetTitle, targetSummary, targetEvent);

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
            if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, title, summaryLead)) {
                continue;
            }

            Double cosine = cosineSimilarity(targetVector, candidate.centroidVector());
            boolean sameChannel = targetChannel != null && targetChannel.equals(candidate.channelKey());
            Set<String> candTokens = extractTokens(title, summaryLead, candEvent);
            int overlap = countOverlap(targetTokens, candTokens);
            double lexicalRatio = (targetTokens.isEmpty() || candTokens.isEmpty())
                    ? 0.0
                    : (double) overlap / Math.max(1, Math.min(targetTokens.size(), candTokens.size()));

            double similarity;
            String reason;
            if (cosine != null && cosine > 0.0) {
                similarity = Math.min(1.0, cosine + (sameChannel ? 0.04 : 0.0));
                if (similarity < 0.35 && overlap == 0 && !sameChannel) {
                    continue;
                }
                reason = similarity >= 0.70 ? "高度相似事件脉络" : "同主题相关进展";
            } else {
                if (overlap == 0 && !sameChannel) {
                    continue;
                }
                similarity = Math.min(0.92, (sameChannel ? 0.32 : 0.12) + lexicalRatio * 0.55);
                if (similarity < 0.30) {
                    continue;
                }
                reason = overlap > 0 ? "共同关注关键词" : "同频道关联动态";
            }

            int sourceCount = candEvent != null && candEvent.distinctSources() > 0
                    ? candEvent.distinctSources()
                    : candidate.distinctSources();
            Instant updatedAt = candEvent != null && candEvent.updatedAt() != null
                    ? candEvent.updatedAt()
                    : (candidate.updatedAt() != null ? candidate.updatedAt() : candidate.lastActiveAt());
            double roundedScore = Math.round(similarity * 1000.0) / 1000.0;

            scored.add(new RelatedEventItem(
                    candidate.clusterId(),
                    candidate.clusterId(),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(title),
                    summaryLead != null ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(summaryLead) : null,
                    candidate.channelKey(),
                    candidate.heatScore(),
                    sourceCount,
                    updatedAt,
                    roundedScore,
                    reason
            ));
        }

        scored.sort(Comparator
                .comparingDouble(RelatedEventItem::similarityScore)
                .thenComparingDouble(RelatedEventItem::heatScore)
                .reversed());
        return new RelatedEventsResponse(scored.size() > limit ? scored.subList(0, limit) : scored);
    }

    static Double cosineSimilarity(List<Double> a, List<Double> b) {
        if (a == null || b == null || a.isEmpty() || a.size() != b.size()) {
            return null;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.size(); i++) {
            double x = a.get(i);
            double y = b.get(i);
            dot += x * y;
            normA += x * x;
            normB += y * y;
        }
        if (normA <= 1e-12 || normB <= 1e-12) {
            return null;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private static Set<String> extractTokens(String title, String summary, EventDocument event) {
        Set<String> tokens = new HashSet<>();
        if (event != null) {
            for (String kw : RadarKeywordExtractor.deriveKeywords(event)) {
                if (kw != null && kw.length() >= 2) {
                    tokens.add(kw.toLowerCase(Locale.ROOT));
                }
            }
        } else {
            EventDocument pseudo = new EventDocument(
                    null, "tmp", "tmp", "", title, summary, null,
                    List.of(), List.of(), List.of(), List.of(), List.of(),
                    0, 0, "passed", false, 0.0, null, null, "1.0"
            );
            for (String kw : RadarKeywordExtractor.deriveKeywords(pseudo)) {
                if (kw != null && kw.length() >= 2) {
                    tokens.add(kw.toLowerCase(Locale.ROOT));
                }
            }
        }
        return tokens;
    }

    private static int countOverlap(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (String token : a) {
            if (b.contains(token)) {
                count++;
            }
        }
        return count;
    }
}
