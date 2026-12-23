package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.EventListItemResponse;
import com.pulsehub.api.api.dto.SourceDirectoryResponse;
import com.pulsehub.api.api.dto.SourceDirectoryResponse.SourceDirectoryItem;
import com.pulsehub.api.api.dto.TopicHubResponse;
import com.pulsehub.api.api.dto.TopicHubResponse.ChannelCount;
import com.pulsehub.api.api.dto.TopicHubResponse.DailyTrendPoint;
import com.pulsehub.api.common.BsonDocumentUtils;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.SafetyStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.bson.Document;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Public read-only discovery endpoints: safe Source Directory and Entity/Topic Hub.
 * Strictly hides internal proxy/credential config and fails closed on sensitive/leader topics.
 */
@Service
public class DiscoveryService {

    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int TREND_DAYS = 7;
    private static final int TOPIC_LOOKBACK_DAYS = 30;
    private static final int MAX_TOPIC_EVENTS = 50;

    private final MongoTemplate mongoTemplate;
    private final ComplianceLexiconService complianceLexiconService;

    @Autowired
    public DiscoveryService(
            MongoTemplate mongoTemplate,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider
    ) {
        this(
                mongoTemplate,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null
        );
    }

    public DiscoveryService(MongoTemplate mongoTemplate, ComplianceLexiconService complianceLexiconService) {
        this.mongoTemplate = mongoTemplate;
        this.complianceLexiconService = complianceLexiconService;
    }

    public SourceDirectoryResponse getSourceDirectory(String channel, String region) {
        List<Criteria> filters = new ArrayList<>();
        filters.add(Criteria.where("enabled").is(true));
        if (channel != null && !channel.isBlank()) {
            filters.add(Criteria.where("default_channel_key").is(channel.trim()));
        }
        if (region != null && !region.isBlank() && !"all".equalsIgnoreCase(region.trim())) {
            filters.add(Criteria.where("region").is(region.trim().toLowerCase(Locale.ROOT)));
        }
        Criteria combined = filters.size() == 1
                ? filters.get(0)
                : new Criteria().andOperator(filters.toArray(Criteria[]::new));

        Query sourceQuery = Query.query(combined)
                .with(Sort.by(Sort.Order.asc("default_channel_key"), Sort.Order.asc("name")));
        // Project only public non-sensitive fields (never expose proxy settings, secrets, or headers).
        sourceQuery.fields()
                .include("source_id")
                .include("name")
                .include("default_channel_key")
                .include("region")
                .include("connector_type")
                .include("circuit_state")
                .include("failure_count")
                .include("circuit_open_until")
                .include("last_fetched_at");

        List<Document> sourceDocs = mongoTemplate.find(sourceQuery, Document.class, "sources");
        if (sourceDocs == null || sourceDocs.isEmpty()) {
            return new SourceDirectoryResponse(List.of(), 0L);
        }

        Instant sevenDaysAgo = Instant.now().minus(TREND_DAYS, ChronoUnit.DAYS);
        Query eventQuery = Query.query(Criteria.where("safety_status").is(SafetyStatus.PASSED.getValue())
                .and("updated_at").gte(sevenDaysAgo));
        eventQuery.fields().include("source_names").include("title").include("summary_lead");
        List<Document> eventDocs = mongoTemplate.find(eventQuery, Document.class, "events");

        DynamicRulesSnapshot rules = dynamicRules();
        Map<String, Long> countBySourceName = new HashMap<>();
        if (eventDocs != null) {
            for (Document evt : eventDocs) {
                String title = BsonDocumentUtils.asString(evt.get("title"), "");
                String summary = BsonDocumentUtils.asString(evt.get("summary_lead"), "");
                if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, title, summary)) {
                    continue;
                }
                Object rawNames = evt.get("source_names");
                if (rawNames instanceof List<?> list) {
                    for (Object item : list) {
                        if (item != null) {
                            String name = item.toString().trim();
                            if (!name.isEmpty()) {
                                countBySourceName.merge(name, 1L, Long::sum);
                            }
                        }
                    }
                }
            }
        }

        Instant now = Instant.now();
        List<SourceDirectoryItem> items = new ArrayList<>();
        for (Document doc : sourceDocs) {
            String name = BsonDocumentUtils.asString(doc.get("name"), "");
            if (name.isBlank() || BuiltInSensitiveWordGuard.hasHardBlockSignal(name, rules)) {
                continue;
            }
            String circuitState = BsonDocumentUtils.asString(doc.get("circuit_state"), "closed");
            int failureCount = BsonDocumentUtils.toInt(doc.get("failure_count"), 0);
            Instant circuitOpenUntil = BsonDocumentUtils.toInstant(doc.get("circuit_open_until"));

            String status;
            if ("open".equalsIgnoreCase(circuitState)
                    || (circuitOpenUntil != null && circuitOpenUntil.isAfter(now))) {
                status = "cooldown";
            } else if (failureCount > 0) {
                status = "degraded";
            } else {
                status = "healthy";
            }

            items.add(new SourceDirectoryItem(
                    BsonDocumentUtils.asString(doc.get("source_id"), ""),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(name),
                    BsonDocumentUtils.asString(doc.get("default_channel_key"), ""),
                    BsonDocumentUtils.asString(doc.get("region"), "domestic"),
                    BsonDocumentUtils.asString(doc.get("connector_type"), "rss"),
                    status,
                    BsonDocumentUtils.toInstant(doc.get("last_fetched_at")),
                    countBySourceName.getOrDefault(name, 0L)
            ));
        }

        return new SourceDirectoryResponse(List.copyOf(items), items.size());
    }

    public TopicHubResponse getTopicHub(String rawTopic, int requestedLimit) {
        String topic = rawTopic == null ? "" : rawTopic.trim();
        int limit = requestedLimit <= 0 ? 20 : Math.min(requestedLimit, MAX_TOPIC_EVENTS);
        DynamicRulesSnapshot rules = dynamicRules();

        // Fail-Closed: block sensitive terms and bare Tier-2 leader names/trend fragments.
        if (topic.isEmpty()
                || BuiltInSensitiveWordGuard.hasHardBlockSignal(topic, rules)
                || BuiltInSensitiveWordGuard.isSensitiveTrendKeyword(topic)) {
            return new TopicHubResponse(topic, true, 0L, List.of(), List.of(), List.of());
        }

        Instant cutoff = Instant.now().minus(TOPIC_LOOKBACK_DAYS, ChronoUnit.DAYS);
        Pattern pattern = Pattern.compile(Pattern.quote(topic), Pattern.CASE_INSENSITIVE);
        Criteria criteria = new Criteria().andOperator(
                Criteria.where("safety_status").is(SafetyStatus.PASSED.getValue()),
                Criteria.where("updated_at").gte(cutoff),
                new Criteria().orOperator(
                        Criteria.where("title").regex(pattern),
                        Criteria.where("summary_lead").regex(pattern),
                        Criteria.where("source_names").regex(pattern),
                        Criteria.where("key_metrics.label").regex(pattern),
                        Criteria.where("key_metrics.value").regex(pattern),
                        Criteria.where("key_metrics.context").regex(pattern)
                )
        );
        Query query = Query.query(criteria)
                .with(Sort.by(Sort.Order.desc("heat_score"), Sort.Order.desc("updated_at")))
                .limit(200);
        List<EventDocument> events = mongoTemplate.find(query, EventDocument.class);
        if (events == null || events.isEmpty()) {
            return new TopicHubResponse(topic, false, 0L, List.of(), emptyDailyTrend(), List.of());
        }

        Map<String, Long> channelCounts = new HashMap<>();
        LocalDate today = LocalDate.now(SHANGHAI_ZONE);
        LocalDate startDay = today.minusDays(TREND_DAYS - 1L);
        Map<LocalDate, List<Double>> dayHeats = new LinkedHashMap<>();
        for (int i = 0; i < TREND_DAYS; i++) {
            dayHeats.put(startDay.plusDays(i), new ArrayList<>());
        }

        List<EventListItemResponse> passedItems = new ArrayList<>();
        for (EventDocument event : events) {
            if (event == null || !SafetyStatus.isPassed(event.safetyStatus()) || isEventBlocked(event, rules)) {
                continue;
            }
            channelCounts.merge(event.channelKey() != null ? event.channelKey() : "unknown", 1L, Long::sum);
            Instant ts = event.updatedAt() != null ? event.updatedAt() : event.publishedAt();
            if (ts != null) {
                LocalDate day = ts.atZone(SHANGHAI_ZONE).toLocalDate();
                List<Double> bucket = dayHeats.get(day);
                if (bucket != null) {
                    bucket.add(event.heatScore());
                }
            }
            passedItems.add(new EventListItemResponse(
                    event.eventId(),
                    event.clusterId(),
                    event.channelKey(),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.title()),
                    event.summaryLead() != null ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.summaryLead()) : null,
                    event.coverImageUrl(),
                    "ready",
                    event.articleCount(),
                    event.distinctSources(),
                    event.sourceNames() != null ? event.sourceNames() : List.of(),
                    event.heatScore(),
                    event.publishedAt(),
                    event.updatedAt()
            ));
        }

        List<ChannelCount> channels = channelCounts.entrySet().stream()
                .map(e -> new ChannelCount(e.getKey(), e.getValue()))
                .sorted(Comparator.comparingLong(ChannelCount::count).reversed())
                .toList();

        List<DailyTrendPoint> dailyTrend = dayHeats.entrySet().stream()
                .map(e -> {
                    List<Double> heats = e.getValue();
                    double avgHeat = heats.isEmpty()
                            ? 0.0
                            : Math.round((heats.stream().mapToDouble(Double::doubleValue).sum() / heats.size()) * 10.0) / 10.0;
                    return new DailyTrendPoint(e.getKey().toString(), heats.size(), avgHeat);
                })
                .toList();

        List<EventListItemResponse> limitedItems = passedItems.size() > limit
                ? passedItems.subList(0, limit)
                : passedItems;

        return new TopicHubResponse(topic, false, passedItems.size(), channels, dailyTrend, List.copyOf(limitedItems));
    }

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
    }

    private static boolean isEventBlocked(EventDocument event, DynamicRulesSnapshot rules) {
        if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, event.title(), event.summaryLead())) {
            return true;
        }
        if (event.sourceNames() != null) {
            for (String src : event.sourceNames()) {
                if (BuiltInSensitiveWordGuard.hasHardBlockSignal(src, rules)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<DailyTrendPoint> emptyDailyTrend() {
        LocalDate today = LocalDate.now(SHANGHAI_ZONE);
        LocalDate startDay = today.minusDays(TREND_DAYS - 1L);
        List<DailyTrendPoint> points = new ArrayList<>(TREND_DAYS);
        for (int i = 0; i < TREND_DAYS; i++) {
            points.add(new DailyTrendPoint(startDay.plusDays(i).toString(), 0L, 0.0));
        }
        return points;
    }
}
