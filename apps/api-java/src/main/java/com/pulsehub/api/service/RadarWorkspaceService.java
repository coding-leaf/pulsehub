package com.pulsehub.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.RadarActivityPointDto;
import com.pulsehub.api.api.dto.RadarDigestKeyChangeDto;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.api.dto.RadarFeedItemDto;
import com.pulsehub.api.api.dto.RadarOriginEventDto;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.api.dto.RadarTrackFromEventResponse;
import com.pulsehub.api.api.dto.RadarWorkspaceResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.RadarSyncPayload;
import com.pulsehub.api.messaging.RadarSyncPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.bson.Document;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Manages event-anchored tracking radars, workspace feeds, unread watermarks,
 * and cached/on-demand AI stage digests.
 */
@Service
public class RadarWorkspaceService {

    private static final String CHANNEL_IN_APP = "in_app";
    private static final double DEFAULT_MIN_SCORE = 0.62;
    private static final int MAX_RADAR_NAME_LEN = 40;
    private static final int MAX_SEMANTIC_QUERY_LEN = 300;
    private static final int MAX_KEYWORDS = 8;
    private static final int MAX_WORKSPACE_LIMIT = 50;
    private static final int MAX_DIGEST_EVENTS = 12;
    private static final int ACTIVITY_DAYS = 7;

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9.+-]{2,32}|[\\u4e00-\\u9fff]{2,12}");
    private static final Set<String> STOP_TOKENS = Set.of(
            "的", "了", "和", "与", "及", "在", "对", "将", "向", "从", "为", "被",
            "发布", "宣布", "表示", "回应", "消息", "今日", "最新", "正式", "关于", "持续"
    );

    private final RadarRuleRepository radarRuleRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EventRepository eventRepository;
    private final MongoTemplate mongoTemplate;
    private final QuotaService quotaService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final RadarSyncPublisher radarSyncPublisher;
    private final AiRpcClient aiRpcClient;
    private final ObjectMapper objectMapper;

    public RadarWorkspaceService(
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            AiRpcClient aiRpcClient,
            ObjectMapper objectMapper
    ) {
        this.radarRuleRepository = radarRuleRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.eventRepository = eventRepository;
        this.mongoTemplate = mongoTemplate;
        this.quotaService = quotaService;
        this.rateLimiter = rateLimiter;
        this.radarSyncPublisher = radarSyncPublisher;
        this.aiRpcClient = aiRpcClient;
        this.objectMapper = objectMapper;
    }

    public List<RadarResponse> listRadars(String userId) {
        List<RadarRuleDocument> radars = radarRuleRepository.findByUserIdOrderByCreatedAtDesc(userId);
        if (radars.isEmpty()) {
            return List.of();
        }

        Map<String, RadarRuleDocument> radarById = radars.stream()
                .collect(Collectors.toMap(RadarRuleDocument::radarId, Function.identity(), (a, b) -> a));

        // Single partial projection to org.bson.Document (avoids N+1 queries and primitive record pitfalls).
        Query logsQuery = Query.query(Criteria.where("user_id").is(userId)
                .and("channel_type").is(CHANNEL_IN_APP));
        logsQuery.fields().include("radar_id").include("created_at").include("read_at");
        List<Document> logDocs = mongoTemplate.find(logsQuery, Document.class, "delivery_logs");

        Map<String, int[]> countsByRadarId = new HashMap<>();
        for (Document doc : logDocs) {
            String radarId = doc.getString("radar_id");
            RadarRuleDocument radar = radarId != null ? radarById.get(radarId) : null;
            if (radar == null) {
                continue;
            }
            int[] counters = countsByRadarId.computeIfAbsent(radarId, k -> new int[2]);
            counters[0]++;
            if (isUnreadLog(doc, radar.lastViewedAt())) {
                counters[1]++;
            }
        }

        return radars.stream()
                .map(radar -> {
                    int[] counters = countsByRadarId.getOrDefault(radar.radarId(), new int[2]);
                    return RadarService.toResponse(radar, counters[1], counters[0]);
                })
                .toList();
    }

    public RadarTrackFromEventResponse trackFromEvent(AuthenticatedUser user, String eventId) {
        EventDocument event = requirePassedEvent(eventId);

        // Idempotency check BEFORE rate limit or radar count quota check.
        Optional<RadarRuleDocument> existingOpt = radarRuleRepository
                .findByUserIdAndOriginClusterId(user.userId(), event.eventId());
        if (existingOpt.isPresent()) {
            RadarRuleDocument existing = existingOpt.get();
            RadarStats stats = computeSingleRadarStats(user.userId(), existing);
            return new RadarTrackFromEventResponse(
                    RadarService.toResponse(existing, stats.unreadCount(), stats.totalMatchedCount()),
                    true
            );
        }

        rateLimiter.checkAllowed(RateLimitPolicies.RADAR_CREATE, user.userId());
        long currentCount = radarRuleRepository.countByUserId(user.userId());
        int radarLimit = quotaService.getRadarLimit(user.planTier());
        if (currentCount >= radarLimit) {
            throw new PulseHubException(
                    ErrorCode.QUOTA_EXCEEDED,
                    "radar limit reached (" + radarLimit + ")"
            );
        }

        Instant now = Instant.now();
        String radarId = "rad_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String name = deriveRadarName(event.title());
        String semanticQuery = deriveSemanticQuery(event.title(), event.summaryLead());
        List<String> keywords = deriveKeywords(event);

        RadarRuleDocument created = new RadarRuleDocument(
                null,
                radarId,
                user.userId(),
                user.userId(),
                name,
                keywords,
                List.of(),
                semanticQuery,
                List.of(),
                null,
                DEFAULT_MIN_SCORE,
                true,
                event.eventId(),
                null,
                now,
                null,
                now,
                now,
                "0.5"
        );
        RadarRuleDocument saved = radarRuleRepository.save(created);
        insertAnchorDeliveryLog(user.userId(), saved, event, now);
        publishRadarUpserted(saved);

        return new RadarTrackFromEventResponse(RadarService.toResponse(saved, 1, 1), false);
    }

    public RadarWorkspaceResponse getWorkspace(AuthenticatedUser user, String radarId, int limit) {
        RadarRuleDocument radar = requireOwnedRadar(user.userId(), radarId);
        int effectiveLimit = Math.max(1, Math.min(limit, MAX_WORKSPACE_LIMIT));

        Query feedQuery = Query.query(Criteria.where("user_id").is(user.userId())
                        .and("radar_id").is(radarId)
                        .and("channel_type").is(CHANNEL_IN_APP))
                .with(Sort.by(Sort.Order.desc("created_at")))
                .limit(effectiveLimit);
        List<DeliveryLogDocument> logs = mongoTemplate.find(feedQuery, DeliveryLogDocument.class);

        Set<String> candidateEventIds = logs.stream()
                .map(DeliveryLogDocument::eventId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new));

        Map<String, EventDocument> passedEventsById = candidateEventIds.isEmpty()
                ? Map.of()
                : eventRepository.findByEventIdInAndSafetyStatus(candidateEventIds, SafetyStatus.PASSED.getValue())
                        .stream()
                        .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                        .collect(Collectors.toMap(EventDocument::eventId, Function.identity(), (a, b) -> a));

        List<RadarFeedItemDto> items = new ArrayList<>();
        Set<String> seenEventIds = new HashSet<>();
        for (DeliveryLogDocument log : logs) {
            EventDocument event = passedEventsById.get(log.eventId());
            if (event == null || !seenEventIds.add(event.eventId())) {
                continue;
            }
            Instant matchedAt = log.createdAt();
            boolean isNew = radar.lastViewedAt() == null
                    || (matchedAt != null && matchedAt.isAfter(radar.lastViewedAt()));
            items.add(new RadarFeedItemDto(
                    log.deliveryId(),
                    event.eventId(),
                    event.title(),
                    event.summaryLead(),
                    event.coverImageUrl(),
                    event.channelKey(),
                    event.sourceNames() != null ? event.sourceNames() : List.of(),
                    event.articleCount(),
                    event.distinctSources(),
                    event.heatScore(),
                    log.matchScore(),
                    log.matchedTerms() != null ? log.matchedTerms() : List.of(),
                    isNew,
                    matchedAt,
                    event.publishedAt()
            ));
        }

        RadarStats stats = computeSingleRadarStats(user.userId(), radar);
        RadarOriginEventDto originEvent = resolveOriginEvent(radar.originClusterId(), passedEventsById);
        RadarDigestResponse latestDigest = radar.latestDigest() != null
                ? toDigestResponse(radar.latestDigest(), false)
                : null;
        RadarResponse radarDto = RadarService.toResponse(radar, stats.unreadCount(), stats.totalMatchedCount());

        return new RadarWorkspaceResponse(
                radarDto,
                originEvent,
                latestDigest,
                stats.unreadCount(),
                stats.totalMatchedCount(),
                stats.activity7d(),
                items
        );
    }

    public void markViewed(AuthenticatedUser user, String radarId) {
        requireOwnedRadar(user.userId(), radarId);
        Instant now = Instant.now();

        mongoTemplate.updateFirst(
                Query.query(Criteria.where("radar_id").is(radarId).and("user_id").is(user.userId())),
                new Update().set("last_viewed_at", now).set("updated_at", now),
                RadarRuleDocument.class
        );
        mongoTemplate.updateMulti(
                Query.query(Criteria.where("user_id").is(user.userId())
                        .and("radar_id").is(radarId)
                        .and("channel_type").is(CHANNEL_IN_APP)
                        .and("read_at").is(null)),
                new Update().set("read_at", now),
                DeliveryLogDocument.class
        );
    }

    public RadarDigestResponse generateDigest(AuthenticatedUser user, String radarId, boolean force) {
        RadarRuleDocument radar = requireOwnedRadar(user.userId(), radarId);
        List<String> passedEventIds = resolvePassedRadarEventIds(user.userId(), radar, MAX_DIGEST_EVENTS);
        if (passedEventIds.isEmpty()) {
            throw new PulseHubException(
                    ErrorCode.NO_PASSED_EVENTS,
                    "这个追踪主题暂时还没有匹配到新动态，待有新进展后再来生成主题简报"
            );
        }

        // Cache check BEFORE rate limit & quota deduction.
        RadarRuleDocument.RadarDigestSnapshot latest = radar.latestDigest();
        if (!force && latest != null && latest.sourceEventIds() != null
                && new HashSet<>(latest.sourceEventIds()).containsAll(passedEventIds)) {
            return toDigestResponse(latest, true);
        }

        rateLimiter.checkAllowed(RateLimitPolicies.RADAR_DIGEST, user.userId());
        quotaService.consume(user.userId(), user.planTier(), QuotaMetric.RADAR_DIGESTS);

        return aiRpcClient.requestRadarDigest(new AiRpcClient.RadarDigestRpcRequest(
                user.userId(),
                radar.radarId(),
                radar.name(),
                radar.semanticQuery() != null ? radar.semanticQuery() : "",
                passedEventIds,
                force,
                null
        ));
    }

    public List<String> resolvePassedRadarEventIds(String userId, RadarRuleDocument radar, int maxEvents) {
        Query logQuery = Query.query(Criteria.where("user_id").is(userId)
                        .and("radar_id").is(radar.radarId())
                        .and("channel_type").is(CHANNEL_IN_APP))
                .with(Sort.by(Sort.Order.desc("created_at")))
                .limit(Math.max(maxEvents * 2, 30));
        logQuery.fields().include("event_id");

        List<Document> logDocs = mongoTemplate.find(logQuery, Document.class, "delivery_logs");
        LinkedHashSet<String> orderedCandidateIds = new LinkedHashSet<>();
        for (Document doc : logDocs) {
            String eventId = doc.getString("event_id");
            if (eventId != null && !eventId.isBlank()) {
                orderedCandidateIds.add(eventId);
            }
        }
        if (radar.originClusterId() != null && !radar.originClusterId().isBlank()) {
            orderedCandidateIds.add(radar.originClusterId());
        }
        if (orderedCandidateIds.isEmpty()) {
            return List.of();
        }

        Set<String> passedSet = eventRepository
                .findByEventIdInAndSafetyStatus(orderedCandidateIds, SafetyStatus.PASSED.getValue())
                .stream()
                .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                .map(EventDocument::eventId)
                .collect(Collectors.toSet());

        return orderedCandidateIds.stream()
                .filter(passedSet::contains)
                .limit(maxEvents)
                .toList();
    }

    private RadarRuleDocument requireOwnedRadar(String userId, String radarId) {
        return radarRuleRepository.findByRadarIdAndUserId(radarId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "radar not found"));
    }

    private EventDocument requirePassedEvent(String eventId) {
        return eventRepository.findByEventIdAndSafetyStatus(eventId, SafetyStatus.PASSED.getValue())
                .filter(event -> SafetyStatus.isPassed(event.safetyStatus()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.EVENT_NOT_FOUND));
    }

    private RadarOriginEventDto resolveOriginEvent(
            String originClusterId,
            Map<String, EventDocument> cachedPassedEvents
    ) {
        if (originClusterId == null || originClusterId.isBlank()) {
            return null;
        }
        EventDocument origin = cachedPassedEvents.get(originClusterId);
        if (origin == null) {
            origin = eventRepository.findByEventIdAndSafetyStatus(originClusterId, SafetyStatus.PASSED.getValue())
                    .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                    .orElse(null);
        }
        if (origin == null) {
            return null;
        }
        return new RadarOriginEventDto(origin.eventId(), origin.title(), origin.channelKey());
    }

    private RadarStats computeSingleRadarStats(String userId, RadarRuleDocument radar) {
        Query statsQuery = Query.query(Criteria.where("user_id").is(userId)
                .and("radar_id").is(radar.radarId())
                .and("channel_type").is(CHANNEL_IN_APP));
        statsQuery.fields().include("created_at").include("read_at");
        List<Document> docs = mongoTemplate.find(statsQuery, Document.class, "delivery_logs");

        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate startDate = today.minusDays(ACTIVITY_DAYS - 1L);
        Map<LocalDate, Integer> dailyCounts = new LinkedHashMap<>();
        for (int i = 0; i < ACTIVITY_DAYS; i++) {
            dailyCounts.put(startDate.plusDays(i), 0);
        }

        int total = 0;
        int unread = 0;
        for (Document doc : docs) {
            total++;
            if (isUnreadLog(doc, radar.lastViewedAt())) {
                unread++;
            }
            Instant createdAt = readInstant(doc.get("created_at"));
            if (createdAt != null) {
                LocalDate day = createdAt.atZone(ZoneOffset.UTC).toLocalDate();
                if (dailyCounts.containsKey(day)) {
                    dailyCounts.put(day, dailyCounts.get(day) + 1);
                }
            }
        }

        List<RadarActivityPointDto> activity7d = dailyCounts.entrySet().stream()
                .map(entry -> new RadarActivityPointDto(entry.getKey().toString(), entry.getValue()))
                .toList();
        return new RadarStats(unread, total, activity7d);
    }

    private void insertAnchorDeliveryLog(
            String userId,
            RadarRuleDocument radar,
            EventDocument event,
            Instant now
    ) {
        DeliveryLogDocument anchor = new DeliveryLogDocument(
                null,
                "dlv_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                "rm:" + userId + ":" + radar.radarId() + ":" + event.eventId() + ":in_app:origin",
                userId,
                radar.radarId(),
                radar.name(),
                event.eventId(),
                event.title(),
                event.summaryLead(),
                event.channelKey(),
                CHANNEL_IN_APP,
                1.0,
                List.of("源事件锚点"),
                "sent",
                null,
                1,
                null,
                now,
                now,
                "0.5"
        );
        try {
            deliveryLogRepository.save(anchor);
        } catch (DuplicateKeyException ignored) {
            // Idempotent anchor already exists.
        }
    }

    private void publishRadarUpserted(RadarRuleDocument radar) {
        RadarSyncPayload payload = new RadarSyncPayload(
                radar.radarId(),
                radar.userId(),
                radar.name(),
                radar.semanticQuery() != null ? radar.semanticQuery() : "",
                radar.keywords() != null ? radar.keywords() : List.of(),
                radar.entities() != null ? radar.entities() : List.of(),
                radar.channelKeys() != null ? radar.channelKeys() : List.of(),
                radar.minMatchScore(),
                radar.enabled()
        );
        try {
            String payloadJson = objectMapper.writeValueAsString(payload);
            radarSyncPublisher.publishRadarSync(StreamEnvelope.radarSync("radar.upserted", null, payloadJson));
        } catch (JsonProcessingException ex) {
            throw new PulseHubException(ErrorCode.INTERNAL_ERROR, "failed to serialize radar sync payload");
        }
    }

    private static boolean isUnreadLog(Document doc, Instant lastViewedAt) {
        if (doc.get("read_at") != null) {
            return false;
        }
        if (lastViewedAt == null) {
            return true;
        }
        Instant createdAt = readInstant(doc.get("created_at"));
        return createdAt != null && createdAt.isAfter(lastViewedAt);
    }

    private static Instant readInstant(Object raw) {
        if (raw instanceof Instant instant) {
            return instant;
        }
        if (raw instanceof Date date) {
            return date.toInstant();
        }
        return null;
    }

    private static RadarDigestResponse toDigestResponse(
            RadarRuleDocument.RadarDigestSnapshot snapshot,
            boolean cached
    ) {
        List<RadarDigestKeyChangeDto> keyChanges = snapshot.keyChanges() == null
                ? List.of()
                : snapshot.keyChanges().stream()
                        .map(kc -> new RadarDigestKeyChangeDto(kc.fact(), kc.eventId(), kc.citeId()))
                        .toList();
        Map<String, String> keyChangeEventByCiteId = new LinkedHashMap<>();
        for (RadarDigestKeyChangeDto kc : keyChanges) {
            if (kc.citeId() != null && !kc.citeId().isBlank()
                    && kc.eventId() != null && !kc.eventId().isBlank()) {
                keyChangeEventByCiteId.putIfAbsent(kc.citeId(), kc.eventId());
            }
        }
        List<CitationDto> citations = snapshot.citations() == null
                ? List.of()
                : snapshot.citations().stream()
                        .map(c -> {
                            String resolvedEventId = c.resolvedEventId();
                            if (resolvedEventId == null && c.citeId() != null) {
                                resolvedEventId = keyChangeEventByCiteId.get(c.citeId());
                            }
                            return new CitationDto(
                                    c.citeId(),
                                    c.articleId(),
                                    c.url(),
                                    c.sourceName(),
                                    c.title(),
                                    c.verbatimQuote(),
                                    resolvedEventId
                            );
                        })
                        .toList();
        return new RadarDigestResponse(
                snapshot.digestId(),
                snapshot.summary(),
                keyChanges,
                citations,
                snapshot.coveredEventCount(),
                snapshot.sourceEventIds() != null ? snapshot.sourceEventIds() : List.of(),
                cached,
                snapshot.generatedAt()
        );
    }

    static String deriveRadarName(String title) {
        String cleaned = title == null ? "事件追踪" : title.trim().replaceAll("\\s+", " ");
        if (cleaned.isEmpty()) {
            return "事件追踪";
        }
        if (cleaned.length() <= MAX_RADAR_NAME_LEN) {
            return cleaned;
        }
        return cleaned.substring(0, MAX_RADAR_NAME_LEN);
    }

    static String deriveSemanticQuery(String title, String summaryLead) {
        String left = title == null ? "" : title.trim();
        String right = summaryLead == null ? "" : summaryLead.trim();
        String combined = (left + " " + right).trim().replaceAll("\\s+", " ");
        if (combined.length() <= MAX_SEMANTIC_QUERY_LEN) {
            return combined;
        }
        return combined.substring(0, MAX_SEMANTIC_QUERY_LEN);
    }

    static List<String> deriveKeywords(EventDocument event) {
        LinkedHashSet<String> keywords = new LinkedHashSet<>();
        if (event.keyMetrics() != null) {
            for (EventDocument.KeyMetric metric : event.keyMetrics()) {
                if (metric != null && metric.label() != null && !metric.label().isBlank()) {
                    addToken(keywords, metric.label());
                }
                if (keywords.size() >= MAX_KEYWORDS) {
                    return List.copyOf(keywords);
                }
            }
        }
        if (event.title() != null) {
            Matcher matcher = TOKEN_PATTERN.matcher(event.title());
            while (matcher.find() && keywords.size() < MAX_KEYWORDS) {
                addToken(keywords, matcher.group());
            }
        }
        return List.copyOf(keywords);
    }

    private static void addToken(Set<String> keywords, String raw) {
        String token = raw.trim();
        if (token.length() < 2 || STOP_TOKENS.contains(token)) {
            return;
        }
        if (token.length() > 32) {
            token = token.substring(0, 32);
        }
        keywords.add(token);
    }

    private record RadarStats(
            int unreadCount,
            int totalMatchedCount,
            List<RadarActivityPointDto> activity7d
    ) {
    }
}
