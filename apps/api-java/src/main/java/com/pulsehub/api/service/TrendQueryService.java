package com.pulsehub.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.EventTrendPointDto;
import com.pulsehub.api.api.dto.EventTrendResponse;
import com.pulsehub.api.api.dto.HotKeywordDto;
import com.pulsehub.api.api.dto.TrendOverviewResponse;
import com.pulsehub.api.api.dto.TrendSeriesPointDto;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Zero-LLM trend overview and per-event heat time-series query service.
 * Enforces Fail-Closed {@code safety_status == "passed"} on every read path.
 */
@Service
public class TrendQueryService {

    private static final Logger log = LoggerFactory.getLogger(TrendQueryService.class);
    private static final String REDIS_HOT_KEY_PREFIX = "pulse:cache:hot:";
    private static final int DEFAULT_DAYS = 7;
    private static final int MAX_DAYS = 30;
    private static final int MAX_HOT_KEYWORDS = 12;

    private static final Pattern EN_TOKEN_PATTERN = Pattern.compile("[A-Za-z][A-Za-z0-9.+-]{1,23}");
    private static final Pattern CJK_SEQ_PATTERN = Pattern.compile("[\\u4e00-\\u9fff]{2,}");
    private static final Pattern CJK_SPLIT_PATTERN = Pattern.compile("[的了和与及在对将向从为被把给让由或等是有无不也都已正]");

    private static final Set<String> EN_STOPWORDS = Set.of(
            "the", "and", "for", "with", "that", "this", "from", "are", "was", "were",
            "will", "have", "has", "new", "into", "over", "after", "about", "more", "than",
            "its", "can", "not", "out", "off", "all", "one", "two", "via", "per", "how",
            "why", "what", "who", "when", "where", "says", "said", "report", "news"
    );

    private static final Set<String> ZH_STOPWORDS = Set.of(
            "报道", "发布", "宣布", "表示", "公司", "回应", "消息", "今日", "目前", "市场",
            "行业", "技术", "产品", "平台", "系统", "相关", "进行", "开展", "推进", "实现",
            "提升", "增长", "同比", "环比", "数据", "显示", "记者", "媒体", "最新", "正式",
            "推出", "上线", "举行", "召开", "会议", "问题", "情况", "工作", "发展", "建设",
            "服务", "功能", "支持", "用户", "企业", "机构", "部门", "方面", "已经", "正在",
            "继续", "进一步", "未来", "今年", "去年", "明年", "近日", "日前", "昨天", "今天",
            "同时", "此外", "不过", "但是", "如果", "因为", "所以", "因此", "通过", "根据",
            "按照", "关于", "围绕", "针对", "来自", "成为", "作为", "以及", "多家", "多个"
    );

    private final MongoTemplate mongoTemplate;
    private final EventClusterRepository eventClusterRepository;
    private final EventRepository eventRepository;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public TrendQueryService(
            MongoTemplate mongoTemplate,
            EventClusterRepository eventClusterRepository,
            EventRepository eventRepository,
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper
    ) {
        this.mongoTemplate = mongoTemplate;
        this.eventClusterRepository = eventClusterRepository;
        this.eventRepository = eventRepository;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public TrendOverviewResponse getOverview(String rawChannelKey, int days) {
        validateDays(days);
        String channelKey = normalizeChannelKey(rawChannelKey);

        if (days == DEFAULT_DAYS) {
            TrendOverviewResponse cached = tryReadRedisCache(channelKey);
            if (cached != null) {
                return cached;
            }
        }

        return buildOverviewFromMongo(channelKey, days);
    }

    public EventTrendResponse getEventTrend(String eventId, int days) {
        validateDays(days);
        PassedEventSnapshot snapshot = verifyPassedEvent(eventId);
        Instant since = Instant.now().minus(Duration.ofDays(days));
        List<EventTrendPointDto> points = queryHeatTimeseries(snapshot.eventId(), since);
        if (points.isEmpty() && snapshot.updatedAt() != null) {
            points = List.of(new EventTrendPointDto(
                    snapshot.updatedAt(),
                    round2(snapshot.heatScore()),
                    Math.max(1, snapshot.articleCount()),
                    Math.max(1, snapshot.distinctSources())
            ));
        }
        return new EventTrendResponse(snapshot.eventId(), snapshot.channelKey(), points);
    }

    private TrendOverviewResponse tryReadRedisCache(String channelKey) {
        if (redisTemplate == null) {
            return null;
        }
        try {
            String raw = redisTemplate.opsForValue().get(REDIS_HOT_KEY_PREFIX + channelKey);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            TrendOverviewResponse parsed = objectMapper.readValue(raw, TrendOverviewResponse.class);
            if (parsed != null && parsed.series() != null && parsed.hotKeywords() != null) {
                List<HotKeywordDto> safeKeywords = parsed.hotKeywords().stream()
                        .filter(k -> k != null && !BuiltInSensitiveWordGuard.isSensitiveTrendKeyword(k.keyword()))
                        .toList();
                return new TrendOverviewResponse(
                        parsed.channelKey(),
                        parsed.days(),
                        parsed.series(),
                        safeKeywords,
                        parsed.activeSourcesCount(),
                        parsed.totalPassedEvents(),
                        parsed.updatedAt()
                );
            }
        } catch (Exception ex) {
            log.debug("Redis hot trend cache fallback for channel={}: {}", channelKey, ex.getMessage());
        }
        return null;
    }

    private TrendOverviewResponse buildOverviewFromMongo(String channelKey, int days) {
        Instant now = Instant.now();
        Instant since = now.minus(Duration.ofDays(days));

        List<Criteria> criteria = new ArrayList<>();
        criteria.add(Criteria.where("safety_status").is(SafetyStatus.PASSED.getValue()));
        if (!"all".equals(channelKey)) {
            criteria.add(Criteria.where("channel_key").is(channelKey));
        }
        Criteria passedCriteria = criteria.size() == 1
                ? criteria.get(0)
                : new Criteria().andOperator(criteria.toArray(Criteria[]::new));

        List<Criteria> windowCriteriaList = new ArrayList<>(criteria);
        windowCriteriaList.add(Criteria.where("updated_at").gte(since));
        Query windowQuery = Query.query(new Criteria().andOperator(windowCriteriaList.toArray(Criteria[]::new)))
                .with(Sort.by(Sort.Order.desc("heat_score")));

        List<EventDocument> events = safeList(mongoTemplate.find(windowQuery, EventDocument.class)).stream()
                .filter(event -> !isHardBlockedEvent(event))
                .toList();
        long activeSourcesCount = mongoTemplate.count(Query.query(Criteria.where("enabled").is(true)), "sources");
        long totalPassedEvents = mongoTemplate.count(Query.query(passedCriteria), EventDocument.class);

        List<TrendSeriesPointDto> series = buildDailySeries(events, days, now);
        List<HotKeywordDto> hotKeywords = extractHotKeywords(events, days, now);

        return new TrendOverviewResponse(
                channelKey,
                days,
                series,
                hotKeywords,
                activeSourcesCount,
                totalPassedEvents,
                now
        );
    }

    private PassedEventSnapshot verifyPassedEvent(String eventId) {
        if (eventId == null || eventId.isBlank()) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }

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
            if (!SafetyStatus.isPassed(event.safetyStatus()) || isHardBlockedEvent(event)) {
                throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
            }
            Instant ts = event.updatedAt() != null ? event.updatedAt() : event.publishedAt();
            return new PassedEventSnapshot(
                    event.eventId(),
                    event.channelKey(),
                    event.heatScore(),
                    event.articleCount(),
                    event.distinctSources(),
                    ts
            );
        }

        if (clusterOpt.isPresent()) {
            EventClusterDocument cluster = clusterOpt.get();
            if (BuiltInSensitiveWordGuard.hasHardBlockSignal(cluster.representativeTitle())) {
                throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
            }
            Instant ts = cluster.updatedAt() != null ? cluster.updatedAt() : cluster.lastActiveAt();
            return new PassedEventSnapshot(
                    cluster.clusterId(),
                    cluster.channelKey(),
                    cluster.heatScore(),
                    cluster.articleCount(),
                    cluster.distinctSources(),
                    ts
            );
        }

        throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
    }

    private List<EventTrendPointDto> queryHeatTimeseries(String eventId, Instant since) {
        try {
            Query query = Query.query(Criteria.where("meta.cluster_id").is(eventId).and("ts").gte(since))
                    .with(Sort.by(Sort.Order.asc("ts")));
            List<Document> docs = safeList(mongoTemplate.find(query, Document.class, "heat_timeseries"));
            List<EventTrendPointDto> points = new ArrayList<>(docs.size());
            for (Document doc : docs) {
                Instant ts = toInstant(doc.get("ts"));
                if (ts == null) {
                    continue;
                }
                points.add(new EventTrendPointDto(
                        ts,
                        round2(toDouble(doc.get("heat_score"), 0.0)),
                        toInt(doc.get("article_velocity"), 0),
                        toInt(doc.get("source_diversity"), 0)
                ));
            }
            return points;
        } catch (Exception ex) {
            log.warn("Failed reading heat_timeseries for event={}: {}", eventId, ex.getMessage());
            return List.of();
        }
    }

    private static List<TrendSeriesPointDto> buildDailySeries(List<EventDocument> events, int days, Instant now) {
        LocalDate todayUtc = LocalDate.ofInstant(now, ZoneOffset.UTC);
        Map<String, BucketAccumulator> buckets = new TreeMap<>();
        for (int i = days - 1; i >= 0; i--) {
            buckets.put(todayUtc.minusDays(i).toString(), new BucketAccumulator());
        }

        for (EventDocument event : events) {
            if (!SafetyStatus.isPassed(event.safetyStatus())) {
                continue;
            }
            Instant ts = event.updatedAt() != null ? event.updatedAt() : event.publishedAt();
            if (ts == null) {
                continue;
            }
            String dayKey = LocalDate.ofInstant(ts, ZoneOffset.UTC).toString();
            buckets.computeIfAbsent(dayKey, k -> new BucketAccumulator())
                    .add(event.articleCount(), event.heatScore());
        }

        List<TrendSeriesPointDto> result = new ArrayList<>(buckets.size());
        for (Map.Entry<String, BucketAccumulator> entry : buckets.entrySet()) {
            BucketAccumulator acc = entry.getValue();
            double avgHeat = acc.eventCount > 0 ? round2(acc.heatSum / acc.eventCount) : 0.0;
            result.add(new TrendSeriesPointDto(
                    entry.getKey(),
                    acc.eventCount,
                    acc.articleCount,
                    avgHeat,
                    round2(acc.maxHeat)
            ));
        }
        return result;
    }

    private static List<HotKeywordDto> extractHotKeywords(List<EventDocument> events, int days, Instant now) {
        Instant cutoff24h = now.minus(Duration.ofHours(24));
        double prevDays = Math.max(1.0, days - 1.0);
        Map<String, KeywordStats> statsByKey = new HashMap<>();

        for (EventDocument event : events) {
            if (!SafetyStatus.isPassed(event.safetyStatus())
                    || event.title() == null
                    || event.title().isBlank()
                    || isHardBlockedEvent(event)) {
                continue;
            }
            Instant ts = event.updatedAt() != null ? event.updatedAt() : event.publishedAt();
            boolean inLast24h = ts != null && !ts.isBefore(cutoff24h);
            Set<String> tokens = extractTokens(event.title());
            for (String token : tokens) {
                String normalized = token.toLowerCase(Locale.ROOT);
                KeywordStats stats = statsByKey.computeIfAbsent(normalized, k -> new KeywordStats(token));
                stats.record(inLast24h, event.heatScore(), event.channelKey(), event.eventId());
            }
        }

        return statsByKey.values().stream()
                .map(stat -> {
                    double prevRate = stat.prevCount / prevDays;
                    double burstRatio = round2((stat.recent24hCount + 1.0) / (prevRate + 1.0));
                    return new HotKeywordDto(
                            stat.displayKeyword,
                            stat.totalCount,
                            burstRatio,
                            stat.sampleChannelKey,
                            stat.sampleEventId
                    );
                })
                .sorted(Comparator.comparingInt(HotKeywordDto::count).reversed()
                        .thenComparing(Comparator.comparingDouble(HotKeywordDto::burstRatio).reversed())
                        .thenComparing(HotKeywordDto::keyword))
                .limit(MAX_HOT_KEYWORDS)
                .toList();
    }

    static Set<String> extractTokens(String text) {
        if (text == null || text.isBlank() || BuiltInSensitiveWordGuard.hasHardBlockSignal(text)) {
            return Set.of();
        }
        String sanitized = BuiltInSensitiveWordGuard.stripLeaderNames(text);
        Set<String> tokens = new LinkedHashSet<>();
        Matcher enMatcher = EN_TOKEN_PATTERN.matcher(sanitized);
        while (enMatcher.find()) {
            String candidate = enMatcher.group();
            if (!EN_STOPWORDS.contains(candidate.toLowerCase(Locale.ROOT))
                    && !BuiltInSensitiveWordGuard.isSensitiveTrendKeyword(candidate)) {
                tokens.add(candidate);
            }
        }

        Matcher cjkMatcher = CJK_SEQ_PATTERN.matcher(sanitized);
        while (cjkMatcher.find()) {
            String seq = cjkMatcher.group();
            for (String segment : CJK_SPLIT_PATTERN.split(seq)) {
                if (segment.length() < 2) {
                    continue;
                }
                if (segment.length() <= 4) {
                    if (!ZH_STOPWORDS.contains(segment)
                            && !BuiltInSensitiveWordGuard.isSensitiveTrendKeyword(segment)) {
                        tokens.add(segment);
                    }
                    continue;
                }
                for (int i = 0; i <= segment.length() - 2; i++) {
                    String bi = segment.substring(i, i + 2);
                    if (!ZH_STOPWORDS.contains(bi)
                            && !BuiltInSensitiveWordGuard.isSensitiveTrendKeyword(bi)) {
                        tokens.add(bi);
                    }
                }
            }
        }
        return tokens;
    }

    private static boolean isHardBlockedEvent(EventDocument event) {
        return event != null && BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(event.title(), event.summaryLead());
    }

    private static void validateDays(int days) {
        if (days < 1 || days > MAX_DAYS) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "days must be between 1 and " + MAX_DAYS);
        }
    }

    private static String normalizeChannelKey(String rawChannelKey) {
        if (rawChannelKey == null || rawChannelKey.isBlank() || "all".equalsIgnoreCase(rawChannelKey.trim())) {
            return "all";
        }
        return rawChannelKey.trim();
    }

    private static <T> List<T> safeList(List<T> items) {
        return items == null ? List.of() : items;
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof Date date) {
            return date.toInstant();
        }
        if (value instanceof String str && !str.isBlank()) {
            try {
                return Instant.parse(str);
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private static double toDouble(Object value, double fallback) {
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    private static int toInt(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record PassedEventSnapshot(
            String eventId,
            String channelKey,
            double heatScore,
            int articleCount,
            int distinctSources,
            Instant updatedAt
    ) {
    }

    private static final class BucketAccumulator {
        private int eventCount;
        private int articleCount;
        private double heatSum;
        private double maxHeat;

        void add(int articles, double heat) {
            this.eventCount += 1;
            this.articleCount += Math.max(0, articles);
            this.heatSum += heat;
            if (heat > this.maxHeat) {
                this.maxHeat = heat;
            }
        }
    }

    private static final class KeywordStats {
        private final String displayKeyword;
        private int totalCount;
        private int recent24hCount;
        private int prevCount;
        private double topHeat = -1.0;
        private String sampleChannelKey;
        private String sampleEventId;

        KeywordStats(String displayKeyword) {
            this.displayKeyword = displayKeyword;
        }

        void record(boolean inLast24h, double heatScore, String channelKey, String eventId) {
            this.totalCount += 1;
            if (inLast24h) {
                this.recent24hCount += 1;
            } else {
                this.prevCount += 1;
            }
            if (heatScore > this.topHeat) {
                this.topHeat = heatScore;
                this.sampleChannelKey = channelKey;
                this.sampleEventId = eventId;
            }
        }
    }
}
