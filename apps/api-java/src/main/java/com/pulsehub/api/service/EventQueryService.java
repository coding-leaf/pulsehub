package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.EventListItemResponse;
import com.pulsehub.api.api.dto.EventPageResponse;
import com.pulsehub.api.api.dto.EventQuery;
import com.pulsehub.api.api.dto.KeyMetricDto;
import com.pulsehub.api.api.dto.SourceMosaicDto;
import com.pulsehub.api.api.dto.TimelineNodeDto;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.SummaryStatus;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Public read query service for plaza listing and event pulse detail.
 * Enforces the Fail-Closed {@code safety_status == "passed"} invariant on every query.
 */
@Service
public class EventQueryService {

    private final MongoTemplate mongoTemplate;
    private final EventClusterRepository eventClusterRepository;
    private final EventRepository eventRepository;

    public EventQueryService(
            MongoTemplate mongoTemplate,
            EventClusterRepository eventClusterRepository,
            EventRepository eventRepository
    ) {
        this.mongoTemplate = mongoTemplate;
        this.eventClusterRepository = eventClusterRepository;
        this.eventRepository = eventRepository;
    }

    public EventPageResponse listEvents(EventQuery query) {
        Criteria combinedCriteria = buildListCriteria(query);
        long total = mongoTemplate.count(Query.query(combinedCriteria), EventClusterDocument.class);
        if (total == 0L) {
            return new EventPageResponse(query.page(), query.pageSize(), 0L, List.of());
        }

        Sort sort = "latest".equals(query.sort())
                ? Sort.by(Sort.Order.desc("last_active_at"), Sort.Order.desc("updated_at"))
                : Sort.by(Sort.Order.desc("heat_score"), Sort.Order.desc("last_active_at"));

        long offset = (long) (query.page() - 1) * query.pageSize();
        Query pageQuery = Query.query(combinedCriteria)
                .with(sort)
                .skip(offset)
                .limit(query.pageSize());

        List<EventClusterDocument> clusters = mongoTemplate.find(pageQuery, EventClusterDocument.class);
        if (clusters.isEmpty()) {
            return new EventPageResponse(query.page(), query.pageSize(), total, List.of());
        }

        List<String> clusterIds = clusters.stream()
                .map(EventClusterDocument::clusterId)
                .toList();

        Map<String, EventDocument> eventsByClusterId = eventRepository
                .findByClusterIdInAndSafetyStatus(clusterIds, SafetyStatus.PASSED.getValue())
                .stream()
                .collect(Collectors.toMap(EventDocument::clusterId, Function.identity(), (a, b) -> a));

        List<EventListItemResponse> items = clusters.stream()
                .filter(cluster -> SafetyStatus.isPassed(cluster.safetyStatus()))
                .filter(cluster -> !isHardBlocked(cluster, eventsByClusterId.get(cluster.clusterId())))
                .map(cluster -> toListItem(cluster, eventsByClusterId.get(cluster.clusterId())))
                .toList();

        return new EventPageResponse(query.page(), query.pageSize(), total, items);
    }

    public EventDetailResponse getEventDetail(String eventId) {
        Optional<EventClusterDocument> clusterOpt = eventClusterRepository.findByClusterId(eventId);
        if (clusterOpt.isPresent() && !SafetyStatus.isPassed(clusterOpt.get().safetyStatus())) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }

        Optional<EventDocument> eventOpt = eventRepository.findByEventIdAndSafetyStatus(
                eventId,
                SafetyStatus.PASSED.getValue()
        );
        if (eventOpt.isPresent()) {
            EventDocument event = eventOpt.get();
            if (!SafetyStatus.isPassed(event.safetyStatus()) || isHardBlocked(clusterOpt.orElse(null), event)) {
                throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
            }
            String summaryStatus = clusterOpt
                    .map(c -> SummaryStatus.normalize(c.summaryStatus()))
                    .orElse(SummaryStatus.READY.getValue());
            return toDetailFromEvent(event, summaryStatus, clusterOpt.orElse(null));
        }

        if (clusterOpt.isPresent()) {
            EventClusterDocument cluster = clusterOpt.get();
            if (BuiltInSensitiveWordGuard.hasHardBlockSignal(cluster.representativeTitle())) {
                throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
            }
            return toDetailFromCluster(cluster);
        }

        throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
    }

    private Criteria buildListCriteria(EventQuery query) {
        List<Criteria> criteria = new ArrayList<>();
        // HARD INVARIANT: never expose pending or blocked clusters on public endpoints.
        criteria.add(Criteria.where("safety_status").is(SafetyStatus.PASSED.getValue()));

        if (query.channelKey() != null) {
            criteria.add(Criteria.where("channel_key").is(query.channelKey()));
        }

        if (query.q() != null) {
            Pattern escapedPattern = Pattern.compile(Pattern.quote(query.q()), Pattern.CASE_INSENSITIVE);
            Set<String> matchedEventClusterIds = findMatchingEventClusterIds(escapedPattern);
            if (matchedEventClusterIds.isEmpty()) {
                criteria.add(Criteria.where("representative_title").regex(escapedPattern));
            } else {
                criteria.add(new Criteria().orOperator(
                        Criteria.where("representative_title").regex(escapedPattern),
                        Criteria.where("cluster_id").in(matchedEventClusterIds)
                ));
            }
        }

        return criteria.size() == 1
                ? criteria.get(0)
                : new Criteria().andOperator(criteria.toArray(Criteria[]::new));
    }

    private Set<String> findMatchingEventClusterIds(Pattern escapedPattern) {
        Query eventSearch = Query.query(new Criteria().andOperator(
                Criteria.where("safety_status").is(SafetyStatus.PASSED.getValue()),
                new Criteria().orOperator(
                        Criteria.where("title").regex(escapedPattern),
                        Criteria.where("summary_lead").regex(escapedPattern)
                )
        ));
        eventSearch.fields().include("cluster_id");
        return mongoTemplate.find(eventSearch, Document.class, "events").stream()
                .map(doc -> doc.getString("cluster_id"))
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toSet());
    }

    private static EventListItemResponse toListItem(EventClusterDocument cluster, EventDocument event) {
        String title = BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                (event != null && hasText(event.title())) ? event.title() : cluster.representativeTitle()
        );
        String summaryLead = (event != null && event.summaryLead() != null)
                ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.summaryLead())
                : null;
        String coverImageUrl = firstNonBlank(event != null ? event.coverImageUrl() : null, cluster.coverImageUrl());
        String summaryStatus = SummaryStatus.normalize(cluster.summaryStatus());
        List<String> sourceNames = (event != null && event.sourceNames() != null && !event.sourceNames().isEmpty())
                ? event.sourceNames()
                : safeList(cluster.sourceNames());
        int articleCount = (event != null && event.articleCount() > 0) ? event.articleCount() : cluster.articleCount();
        int distinctSources = (event != null && event.distinctSources() > 0)
                ? event.distinctSources()
                : cluster.distinctSources();
        double heatScore = (event != null && event.heatScore() > 0) ? event.heatScore() : cluster.heatScore();
        Instant publishedAt = (event != null && event.publishedAt() != null) ? event.publishedAt() : cluster.firstSeenAt();
        Instant updatedAt = firstNonNull(
                event != null ? event.updatedAt() : null,
                cluster.updatedAt(),
                cluster.lastActiveAt()
        );

        return new EventListItemResponse(
                cluster.clusterId(),
                cluster.clusterId(),
                cluster.channelKey(),
                title,
                summaryLead,
                coverImageUrl,
                summaryStatus,
                articleCount,
                distinctSources,
                sourceNames,
                heatScore,
                publishedAt,
                updatedAt
        );
    }

    private static EventDetailResponse toDetailFromEvent(
            EventDocument event,
            String summaryStatus,
            EventClusterDocument fallbackCluster
    ) {
        String coverImageUrl = firstNonBlank(
                event.coverImageUrl(),
                fallbackCluster != null ? fallbackCluster.coverImageUrl() : null
        );
        List<KeyMetricDto> metrics = safeList(event.keyMetrics()).stream()
                .map(m -> new KeyMetricDto(
                        BuiltInSensitiveWordGuard.sanitizeLeaderNames(m.label()),
                        BuiltInSensitiveWordGuard.sanitizeLeaderNames(m.value()),
                        BuiltInSensitiveWordGuard.sanitizeLeaderNames(m.context()),
                        m.citeId()
                ))
                .toList();
        List<SourceMosaicDto> mosaic = safeList(event.sourceMosaic()).stream()
                .map(s -> new SourceMosaicDto(
                        s.sourceId(),
                        s.sourceName(),
                        BuiltInSensitiveWordGuard.sanitizeLeaderNames(s.angle()),
                        s.citeId()
                ))
                .toList();
        List<TimelineNodeDto> timeline = safeList(event.timeline()).stream()
                .map(t -> new TimelineNodeDto(
                        t.ts(),
                        t.nodeType(),
                        BuiltInSensitiveWordGuard.sanitizeLeaderNames(t.fact()),
                        t.citeId()
                ))
                .toList();
        String fallbackEventId = firstNonBlank(event.eventId(), event.clusterId());
        List<CitationDto> citations = safeList(event.citations()).stream()
                .map(c -> new CitationDto(
                        c.citeId(),
                        c.articleId(),
                        c.url(),
                        c.sourceName(),
                        BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.title()),
                        BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.verbatimQuote()),
                        firstNonBlank(c.resolvedEventId(), fallbackEventId)
                ))
                .toList();

        return new EventDetailResponse(
                event.eventId(),
                event.clusterId(),
                event.channelKey(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.title()),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.summaryLead()),
                coverImageUrl,
                summaryStatus,
                event.articleCount(),
                event.distinctSources(),
                safeList(event.sourceNames()),
                event.heatScore(),
                metrics,
                mosaic,
                timeline,
                citations,
                event.publishedAt(),
                event.updatedAt()
        );
    }

    private static EventDetailResponse toDetailFromCluster(EventClusterDocument cluster) {
        Instant updatedAt = firstNonNull(cluster.updatedAt(), cluster.lastActiveAt(), cluster.firstSeenAt());
        String coverImageUrl = hasText(cluster.coverImageUrl()) ? cluster.coverImageUrl() : null;
        return new EventDetailResponse(
                cluster.clusterId(),
                cluster.clusterId(),
                cluster.channelKey(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(cluster.representativeTitle()),
                null,
                coverImageUrl,
                SummaryStatus.normalize(cluster.summaryStatus()),
                cluster.articleCount(),
                cluster.distinctSources(),
                safeList(cluster.sourceNames()),
                cluster.heatScore(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                cluster.firstSeenAt(),
                updatedAt
        );
    }

    private static boolean isHardBlocked(EventClusterDocument cluster, EventDocument event) {
        if (cluster != null && BuiltInSensitiveWordGuard.hasHardBlockSignal(cluster.representativeTitle())) {
            return true;
        }
        if (event == null) {
            return false;
        }
        if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(event.title(), event.summaryLead())) {
            return true;
        }
        for (var metric : safeList(event.keyMetrics())) {
            if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(metric.label(), metric.value(), metric.context())) {
                return true;
            }
        }
        for (var node : safeList(event.timeline())) {
            if (BuiltInSensitiveWordGuard.hasHardBlockSignal(node.fact())) {
                return true;
            }
        }
        for (var citation : safeList(event.citations())) {
            if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(citation.title(), citation.verbatimQuote())) {
                return true;
            }
        }
        return false;
    }

    private static <T> List<T> safeList(List<T> items) {
        return items == null ? List.of() : items;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (hasText(primary)) {
            return primary;
        }
        return hasText(fallback) ? fallback : null;
    }

    private static Instant firstNonNull(Instant a, Instant b, Instant c) {
        if (a != null) {
            return a;
        }
        if (b != null) {
            return b;
        }
        return c != null ? c : Instant.now();
    }
}
