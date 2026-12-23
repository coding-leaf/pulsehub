package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.EventListItemResponse;
import com.pulsehub.api.api.dto.EventPageResponse;
import com.pulsehub.api.api.dto.EventPageResponse.SearchMeta;
import com.pulsehub.api.api.dto.EventQuery;
import com.pulsehub.api.api.dto.KeyMetricDto;
import com.pulsehub.api.api.dto.SourceMosaicDto;
import com.pulsehub.api.api.dto.TimelineNodeDto;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.SummaryStatus;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.AiRpcClient.SemanticSearchHit;
import com.pulsehub.api.messaging.AiRpcClient.SemanticSearchResult;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.bson.Document;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final ComplianceLexiconService complianceLexiconService;
    private final AiRpcClient aiRpcClient;

    @Autowired
    public EventQueryService(
            MongoTemplate mongoTemplate,
            EventClusterRepository eventClusterRepository,
            EventRepository eventRepository,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider,
            ObjectProvider<AiRpcClient> aiRpcClientProvider
    ) {
        this(
                mongoTemplate,
                eventClusterRepository,
                eventRepository,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                aiRpcClientProvider != null ? aiRpcClientProvider.getIfAvailable() : null
        );
    }

    public EventQueryService(
            MongoTemplate mongoTemplate,
            EventClusterRepository eventClusterRepository,
            EventRepository eventRepository
    ) {
        this(mongoTemplate, eventClusterRepository, eventRepository, (ComplianceLexiconService) null, (AiRpcClient) null);
    }

    public EventQueryService(
            MongoTemplate mongoTemplate,
            EventClusterRepository eventClusterRepository,
            EventRepository eventRepository,
            ComplianceLexiconService complianceLexiconService
    ) {
        this(mongoTemplate, eventClusterRepository, eventRepository, complianceLexiconService, null);
    }

    public EventQueryService(
            MongoTemplate mongoTemplate,
            EventClusterRepository eventClusterRepository,
            EventRepository eventRepository,
            ComplianceLexiconService complianceLexiconService,
            AiRpcClient aiRpcClient
    ) {
        this.mongoTemplate = mongoTemplate;
        this.eventClusterRepository = eventClusterRepository;
        this.eventRepository = eventRepository;
        this.complianceLexiconService = complianceLexiconService;
        this.aiRpcClient = aiRpcClient;
    }

    public EventPageResponse listEvents(EventQuery query) {
        DynamicRulesSnapshot rules = dynamicRules();

        // Fail-Closed query moderation: blocked search terms return empty immediately without RPC or DB lookup.
        if (query.q() != null && BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(query.q(), rules)) {
            return new EventPageResponse(
                    query.page(), query.pageSize(), 0L, List.of(),
                    new SearchMeta("keyword_only", true)
            );
        }

        List<String> regionSourceNames = resolveRegionSourceNames(query.region());
        if (!"all".equals(query.region()) && regionSourceNames.isEmpty()) {
            return new EventPageResponse(
                    query.page(), query.pageSize(), 0L, List.of(),
                    query.q() != null ? new SearchMeta("keyword_only", false) : null
            );
        }

        // Hybrid semantic search fusion when q is present and search_mode != "keyword".
        if (query.q() != null && !"keyword".equals(query.searchMode()) && aiRpcClient != null) {
            SemanticSearchResult semResult = aiRpcClient.requestSemanticSearch(query.q(), query.channelKey(), 40);
            if ("blocked".equals(semResult.status()) || "blocked".equals(semResult.mode())) {
                return new EventPageResponse(
                        query.page(), query.pageSize(), 0L, List.of(),
                        new SearchMeta("keyword_only", true)
                );
            }
            if ("hybrid_vector".equals(semResult.mode()) && semResult.hits() != null && !semResult.hits().isEmpty()) {
                return listEventsHybridFused(query, regionSourceNames, semResult.hits(), rules);
            }
        }

        Criteria combinedCriteria = buildListCriteria(query, regionSourceNames);
        long total = mongoTemplate.count(Query.query(combinedCriteria), EventClusterDocument.class);
        SearchMeta searchMeta = query.q() != null ? new SearchMeta("keyword_only", false) : null;
        if (total == 0L) {
            return new EventPageResponse(query.page(), query.pageSize(), 0L, List.of(), searchMeta);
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
            return new EventPageResponse(query.page(), query.pageSize(), total, List.of(), searchMeta);
        }

        List<String> clusterIds = clusters.stream()
                .map(EventClusterDocument::clusterId)
                .toList();

        Map<String, EventDocument> eventsByClusterId = eventRepository
                .findByClusterIdInAndSafetyStatus(clusterIds, SafetyStatus.PASSED.getValue())
                .stream()
                .collect(Collectors.toMap(EventDocument::clusterId, Function.identity(), (a, b) -> a));

        List<EventClusterDocument> passedClusters = clusters.stream()
                .filter(cluster -> SafetyStatus.isPassed(cluster.safetyStatus()))
                .toList();
        List<EventListItemResponse> items = passedClusters.stream()
                .filter(cluster -> !isHardBlocked(cluster, eventsByClusterId.get(cluster.clusterId()), rules))
                .map(cluster -> toListItem(cluster, eventsByClusterId.get(cluster.clusterId())))
                .toList();

        long filteredOut = clusters.size() - items.size();
        long adjustedTotal = Math.max(items.size(), total - filteredOut);
        return new EventPageResponse(query.page(), query.pageSize(), adjustedTotal, items, searchMeta);
    }

    private EventPageResponse listEventsHybridFused(
            EventQuery query,
            List<String> regionSourceNames,
            List<SemanticSearchHit> semanticHits,
            DynamicRulesSnapshot rules
    ) {
        Map<String, Double> semanticScoreByClusterId = new LinkedHashMap<>();
        for (SemanticSearchHit hit : semanticHits) {
            semanticScoreByClusterId.merge(hit.clusterId(), hit.semanticScore(), Math::max);
        }

        Criteria facetCriteria = buildFacetCriteria(query, regionSourceNames);
        Pattern escapedPattern = Pattern.compile(Pattern.quote(query.q()), Pattern.CASE_INSENSITIVE);
        Set<String> keywordEventClusterIds = findMatchingEventClusterIds(escapedPattern);

        List<Criteria> matchBranches = new ArrayList<>();
        matchBranches.add(Criteria.where("representative_title").regex(escapedPattern));
        if (!keywordEventClusterIds.isEmpty()) {
            matchBranches.add(Criteria.where("cluster_id").in(keywordEventClusterIds));
        }
        matchBranches.add(Criteria.where("cluster_id").in(semanticScoreByClusterId.keySet()));

        Criteria fusedCriteria = new Criteria().andOperator(
                facetCriteria,
                new Criteria().orOperator(matchBranches.toArray(Criteria[]::new))
        );

        List<EventClusterDocument> candidates = mongoTemplate.find(
                Query.query(fusedCriteria).limit(120),
                EventClusterDocument.class
        );
        if (candidates == null || candidates.isEmpty()) {
            return new EventPageResponse(
                    query.page(), query.pageSize(), 0L, List.of(),
                    new SearchMeta("hybrid_vector", false)
            );
        }

        List<String> clusterIds = candidates.stream().map(EventClusterDocument::clusterId).toList();
        Map<String, EventDocument> eventsByClusterId = eventRepository
                .findByClusterIdInAndSafetyStatus(clusterIds, SafetyStatus.PASSED.getValue())
                .stream()
                .collect(Collectors.toMap(EventDocument::clusterId, Function.identity(), (a, b) -> a));

        record ScoredItem(EventListItemResponse item, double relevance, double heat, Instant activeAt) {
        }

        List<ScoredItem> scored = new ArrayList<>();
        for (EventClusterDocument cluster : candidates) {
            if (!SafetyStatus.isPassed(cluster.safetyStatus())) {
                continue;
            }
            EventDocument event = eventsByClusterId.get(cluster.clusterId());
            if (isHardBlocked(cluster, event, rules)) {
                continue;
            }
            EventListItemResponse item = toListItem(cluster, event);
            double semScore = semanticScoreByClusterId.getOrDefault(cluster.clusterId(), 0.0);
            boolean kwHit = escapedPattern.matcher(cluster.representativeTitle() != null ? cluster.representativeTitle() : "").find()
                    || keywordEventClusterIds.contains(cluster.clusterId());
            double kwScore = kwHit ? 1.0 : 0.0;
            double heatBoost = Math.min(0.10, item.heatScore() / 1000.0);
            double relevance = semScore * 0.70 + kwScore * 0.30 + heatBoost;
            Instant activeAt = cluster.lastActiveAt() != null ? cluster.lastActiveAt() : item.updatedAt();
            scored.add(new ScoredItem(item, relevance, item.heatScore(), activeAt));
        }

        if ("latest".equals(query.sort())) {
            scored.sort(Comparator.comparing(ScoredItem::activeAt, Comparator.nullsLast(Comparator.reverseOrder())));
        } else if ("heat".equals(query.sort())) {
            scored.sort(Comparator.comparingDouble(ScoredItem::heat).reversed());
        } else {
            scored.sort(Comparator.comparingDouble(ScoredItem::relevance).thenComparingDouble(ScoredItem::heat).reversed());
        }

        long total = scored.size();
        int fromIdx = (query.page() - 1) * query.pageSize();
        List<EventListItemResponse> pageItems = fromIdx >= scored.size()
                ? List.of()
                : scored.subList(fromIdx, Math.min(fromIdx + query.pageSize(), scored.size()))
                        .stream()
                        .map(ScoredItem::item)
                        .toList();

        return new EventPageResponse(
                query.page(), query.pageSize(), total, pageItems,
                new SearchMeta("hybrid_vector", false)
        );
    }

    public EventDetailResponse getEventDetail(String eventId) {
        Optional<EventClusterDocument> clusterOpt = eventClusterRepository.findByClusterId(eventId);
        if (clusterOpt.isPresent() && !SafetyStatus.isPassed(clusterOpt.get().safetyStatus())) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }

        DynamicRulesSnapshot rules = dynamicRules();
        Optional<EventDocument> eventOpt = eventRepository.findByEventIdAndSafetyStatus(
                eventId,
                SafetyStatus.PASSED.getValue()
        );
        if (eventOpt.isPresent()) {
            EventDocument event = eventOpt.get();
            if (!SafetyStatus.isPassed(event.safetyStatus()) || isHardBlocked(clusterOpt.orElse(null), event, rules)) {
                throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
            }
            String summaryStatus = clusterOpt
                    .map(c -> SummaryStatus.normalize(c.summaryStatus()))
                    .orElse(SummaryStatus.READY.getValue());
            return toDetailFromEvent(event, summaryStatus, clusterOpt.orElse(null));
        }

        if (clusterOpt.isPresent()) {
            EventClusterDocument cluster = clusterOpt.get();
            if (isHardBlocked(cluster, null, rules)) {
                throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
            }
            return toDetailFromCluster(cluster);
        }

        throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
    }

    private List<String> resolveRegionSourceNames(String region) {
        if (region == null || "all".equals(region)) {
            return List.of();
        }
        Query sourceQuery = Query.query(Criteria.where("region").is(region));
        sourceQuery.fields().include("name");
        List<Document> docs = mongoTemplate.find(sourceQuery, Document.class, "sources");
        if (docs == null || docs.isEmpty()) {
            return List.of();
        }
        Set<String> names = new LinkedHashSet<>();
        for (Document doc : docs) {
            String name = doc.getString("name");
            if (name != null && !name.isBlank()) {
                names.add(name.trim());
            }
        }
        return List.copyOf(names);
    }

    private Criteria buildFacetCriteria(EventQuery query, List<String> regionSourceNames) {
        List<Criteria> criteria = new ArrayList<>();
        // HARD INVARIANT: never expose pending or blocked clusters on public endpoints.
        criteria.add(Criteria.where("safety_status").is(SafetyStatus.PASSED.getValue()));

        if (query.channelKey() != null) {
            criteria.add(Criteria.where("channel_key").is(query.channelKey()));
        }
        if ("ready".equals(query.summaryStatus())) {
            criteria.add(Criteria.where("summary_status").is(SummaryStatus.READY.getValue()));
        }
        if (!"all".equals(query.timeRange())) {
            Instant cutoff = switch (query.timeRange()) {
                case "24h" -> Instant.now().minus(24, ChronoUnit.HOURS);
                case "7d" -> Instant.now().minus(7, ChronoUnit.DAYS);
                case "30d" -> Instant.now().minus(30, ChronoUnit.DAYS);
                default -> null;
            };
            if (cutoff != null) {
                criteria.add(Criteria.where("last_active_at").gte(cutoff));
            }
        }
        if (regionSourceNames != null && !regionSourceNames.isEmpty()) {
            criteria.add(Criteria.where("source_names").in(regionSourceNames));
        }
        if (query.source() != null) {
            criteria.add(Criteria.where("source_names").is(query.source()));
        }

        return criteria.size() == 1
                ? criteria.get(0)
                : new Criteria().andOperator(criteria.toArray(Criteria[]::new));
    }

    private Criteria buildListCriteria(EventQuery query, List<String> regionSourceNames) {
        Criteria facetCriteria = buildFacetCriteria(query, regionSourceNames);
        if (query.q() == null) {
            return facetCriteria;
        }
        Pattern escapedPattern = Pattern.compile(Pattern.quote(query.q()), Pattern.CASE_INSENSITIVE);
        Set<String> matchedEventClusterIds = findMatchingEventClusterIds(escapedPattern);
        Criteria qCriteria = matchedEventClusterIds.isEmpty()
                ? Criteria.where("representative_title").regex(escapedPattern)
                : new Criteria().orOperator(
                        Criteria.where("representative_title").regex(escapedPattern),
                        Criteria.where("cluster_id").in(matchedEventClusterIds)
                );
        return new Criteria().andOperator(facetCriteria, qCriteria);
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

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
    }

    private static boolean isHardBlocked(
            EventClusterDocument cluster,
            EventDocument event,
            DynamicRulesSnapshot rules
    ) {
        if (cluster != null) {
            if (BuiltInSensitiveWordGuard.hasHardBlockSignal(cluster.representativeTitle(), rules)) {
                return true;
            }
            for (String sourceName : safeList(cluster.sourceNames())) {
                if (BuiltInSensitiveWordGuard.hasHardBlockSignal(sourceName, rules)) {
                    return true;
                }
            }
        }
        if (event == null) {
            return false;
        }
        if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, event.title(), event.summaryLead())) {
            return true;
        }
        for (String sourceName : safeList(event.sourceNames())) {
            if (BuiltInSensitiveWordGuard.hasHardBlockSignal(sourceName, rules)) {
                return true;
            }
        }
        for (var metric : safeList(event.keyMetrics())) {
            if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, metric.label(), metric.value(), metric.context())) {
                return true;
            }
        }
        for (var mosaic : safeList(event.sourceMosaic())) {
            if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, mosaic.angle(), mosaic.sourceName())) {
                return true;
            }
        }
        for (var node : safeList(event.timeline())) {
            if (BuiltInSensitiveWordGuard.hasHardBlockSignal(node.fact(), rules)) {
                return true;
            }
        }
        for (var citation : safeList(event.citations())) {
            if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, citation.sourceName(), citation.title(), citation.verbatimQuote())) {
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
