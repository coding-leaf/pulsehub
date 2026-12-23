package com.pulsehub.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.RadarActivityPointDto;
import com.pulsehub.api.api.dto.RadarDigestArchiveResponse;
import com.pulsehub.api.api.dto.RadarDigestDeliverResponse;
import com.pulsehub.api.api.dto.RadarDigestKeyChangeDto;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.api.dto.RadarFeedItemDto;
import com.pulsehub.api.api.dto.RadarOriginEventDto;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.api.dto.RadarTrackFromEventResponse;
import com.pulsehub.api.api.dto.RadarWorkspaceResponse;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.EditorialTextUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.RadarSyncPayload;
import com.pulsehub.api.messaging.RadarSyncPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.notification.WebhookClient;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.SecretBox;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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

    private static final Logger log = LoggerFactory.getLogger(RadarWorkspaceService.class);
    private static final String CHANNEL_IN_APP = "in_app";
    private static final double DEFAULT_MIN_SCORE = 0.62;
    private static final int MAX_WORKSPACE_LIMIT = 50;
    private static final int ACTIVITY_DAYS = 7;

    private final RadarRuleRepository radarRuleRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EventRepository eventRepository;
    private final NotificationChannelRepository channelRepository;
    private final UserRepository userRepository;
    private final RadarDigestService digestService;
    private final MongoTemplate mongoTemplate;
    private final QuotaService quotaService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final RadarSyncPublisher radarSyncPublisher;
    private final ObjectMapper objectMapper;
    private final ComplianceLexiconService complianceLexiconService;
    private final EffectivePlanService effectivePlanService;

    @Autowired
    public RadarWorkspaceService(
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            UserRepository userRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            AiRpcClient aiRpcClient,
            SecretBox secretBox,
            MailSender mailSender,
            WebhookClient webhookClient,
            PulseHubProperties properties,
            ObjectMapper objectMapper,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider,
            ObjectProvider<EffectivePlanService> effectivePlanServiceProvider
    ) {
        this(
                radarRuleRepository,
                deliveryLogRepository,
                eventRepository,
                channelRepository,
                userRepository,
                mongoTemplate,
                quotaService,
                rateLimiter,
                radarSyncPublisher,
                aiRpcClient,
                secretBox,
                mailSender,
                webhookClient,
                properties,
                objectMapper,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                effectivePlanServiceProvider != null ? effectivePlanServiceProvider.getIfAvailable() : null
        );
    }

    public RadarWorkspaceService(
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            UserRepository userRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            AiRpcClient aiRpcClient,
            SecretBox secretBox,
            MailSender mailSender,
            WebhookClient webhookClient,
            PulseHubProperties properties,
            ObjectMapper objectMapper
    ) {
        this(
                radarRuleRepository,
                deliveryLogRepository,
                eventRepository,
                channelRepository,
                userRepository,
                mongoTemplate,
                quotaService,
                rateLimiter,
                radarSyncPublisher,
                aiRpcClient,
                secretBox,
                mailSender,
                webhookClient,
                properties,
                objectMapper,
                (ComplianceLexiconService) null,
                (EffectivePlanService) null
        );
    }

    public RadarWorkspaceService(
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            UserRepository userRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            AiRpcClient aiRpcClient,
            SecretBox secretBox,
            MailSender mailSender,
            WebhookClient webhookClient,
            PulseHubProperties properties,
            ObjectMapper objectMapper,
            ComplianceLexiconService complianceLexiconService
    ) {
        this(
                radarRuleRepository,
                deliveryLogRepository,
                eventRepository,
                channelRepository,
                userRepository,
                mongoTemplate,
                quotaService,
                rateLimiter,
                radarSyncPublisher,
                aiRpcClient,
                secretBox,
                mailSender,
                webhookClient,
                properties,
                objectMapper,
                complianceLexiconService,
                null
        );
    }

    public RadarWorkspaceService(
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            UserRepository userRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            AiRpcClient aiRpcClient,
            SecretBox secretBox,
            MailSender mailSender,
            WebhookClient webhookClient,
            PulseHubProperties properties,
            ObjectMapper objectMapper,
            ComplianceLexiconService complianceLexiconService,
            EffectivePlanService effectivePlanService
    ) {
        this.radarRuleRepository = radarRuleRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.eventRepository = eventRepository;
        this.channelRepository = channelRepository;
        this.userRepository = userRepository;
        this.mongoTemplate = mongoTemplate;
        this.quotaService = quotaService;
        this.rateLimiter = rateLimiter;
        this.radarSyncPublisher = radarSyncPublisher;
        this.objectMapper = objectMapper;
        this.complianceLexiconService = complianceLexiconService;
        this.effectivePlanService = effectivePlanService;
        this.digestService = new RadarDigestService(
                radarRuleRepository,
                deliveryLogRepository,
                eventRepository,
                channelRepository,
                userRepository,
                mongoTemplate,
                quotaService,
                rateLimiter,
                aiRpcClient,
                new com.pulsehub.api.notification.ExternalNotificationDispatcher(secretBox, mailSender, webhookClient),
                properties,
                complianceLexiconService,
                effectivePlanService
        );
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
        logsQuery.fields().include("radar_id").include("event_id").include("created_at").include("read_at").include("matched_terms");
        List<Document> logDocs = mongoTemplate.find(logsQuery, Document.class, "delivery_logs");

        Set<String> candidateEventIds = new LinkedHashSet<>();
        for (Document doc : logDocs) {
            String eventId = doc.getString("event_id");
            if (eventId != null && !eventId.isBlank()) {
                candidateEventIds.add(eventId);
            }
        }
        Map<String, EventDocument> passedEventsById = candidateEventIds.isEmpty()
                ? Map.of()
                : eventRepository.findByEventIdInAndSafetyStatus(candidateEventIds, SafetyStatus.PASSED.getValue())
                        .stream()
                        .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                        .collect(Collectors.toMap(EventDocument::eventId, Function.identity(), (a, b) -> a));

        DynamicRulesSnapshot rules = dynamicRules();
        Map<String, int[]> countsByRadarId = new HashMap<>();
        Map<String, Set<String>> seenEventsByRadarId = new HashMap<>();
        for (Document doc : logDocs) {
            String radarId = doc.getString("radar_id");
            RadarRuleDocument radar = radarId != null ? radarById.get(radarId) : null;
            if (radar == null) {
                continue;
            }
            String eventId = doc.getString("event_id");
            EventDocument event = eventId != null ? passedEventsById.get(eventId) : null;
            if (event == null || isEventHardBlocked(event, rules) || isMatchedTermsBlocked(doc.get("matched_terms"), rules)) {
                continue;
            }
            Set<String> seen = seenEventsByRadarId.computeIfAbsent(radarId, k -> new HashSet<>());
            if (!seen.add(eventId)) {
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
        String effectivePlanTier = effectivePlanService != null
                ? effectivePlanService.resolvePlanTier(user.userId(), user.planTier())
                : user.planTier();
        int radarLimit = quotaService.getRadarLimit(effectivePlanTier);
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
                RadarRuleDocument.CURRENT_SCHEMA_VERSION
        );
        RadarRuleDocument saved = radarRuleRepository.save(created);
        insertAnchorDeliveryLog(user.userId(), saved, event, now);
        publishRadarUpserted(saved);

        return new RadarTrackFromEventResponse(RadarService.toResponse(saved, 0, 1), false);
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

        DynamicRulesSnapshot rules = dynamicRules();
        List<RadarFeedItemDto> items = new ArrayList<>();
        Set<String> seenEventIds = new HashSet<>();
        for (DeliveryLogDocument log : logs) {
            EventDocument event = passedEventsById.get(log.eventId());
            if (event == null || isFeedItemBlocked(event, log, rules) || !seenEventIds.add(event.eventId())) {
                continue;
            }
            Instant matchedAt = log.createdAt();
            boolean isNew = radar.lastViewedAt() == null
                    || (matchedAt != null && matchedAt.isAfter(radar.lastViewedAt()));
            List<String> sanitizedTerms = log.matchedTerms() == null
                    ? List.of()
                    : log.matchedTerms().stream()
                            .map(BuiltInSensitiveWordGuard::sanitizeLeaderNames)
                            .toList();
            items.add(new RadarFeedItemDto(
                    log.deliveryId(),
                    event.eventId(),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.title()),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.summaryLead()),
                    event.coverImageUrl(),
                    event.channelKey(),
                    event.sourceNames() != null ? event.sourceNames() : List.of(),
                    event.articleCount(),
                    event.distinctSources(),
                    event.heatScore(),
                    log.matchScore(),
                    sanitizedTerms,
                    isNew,
                    matchedAt,
                    event.publishedAt(),
                    log.effectiveAlertType(),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(log.alertReason())
            ));
        }

        RadarStats stats = computeSingleRadarStats(user.userId(), radar, passedEventsById, rules);
        RadarOriginEventDto originEvent = resolveOriginEvent(radar.originClusterId(), passedEventsById, rules);
        RadarDigestResponse latestDigest = radar.latestDigest() != null
                ? RadarDigestService.toDigestResponse(radar.latestDigest(), false, rules)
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

    public RadarDigestArchiveResponse listDigestArchive(AuthenticatedUser user, String radarId, int limit) {
        return digestService.listDigestArchive(user, radarId, limit);
    }

    public RadarDigestResponse generateDigest(AuthenticatedUser user, String radarId, boolean force) {
        return digestService.generateDigest(user, radarId, force);
    }

    public RadarDigestDeliverResponse deliverDigestForUser(AuthenticatedUser user, String radarId) {
        return digestService.deliverDigestForUser(user, radarId);
    }

    public RadarDigestDeliverResponse deliverDigestToChannels(RadarRuleDocument radar, boolean forceGenerate) {
        return digestService.deliverDigestToChannels(radar, forceGenerate);
    }

    public List<String> resolvePassedRadarEventIds(String userId, RadarRuleDocument radar, int maxEvents) {
        return digestService.resolvePassedRadarEventIds(userId, radar, maxEvents);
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
            Map<String, EventDocument> cachedPassedEvents,
            DynamicRulesSnapshot rules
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
        if (origin == null || BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, origin.title(), origin.summaryLead())) {
            return null;
        }
        return new RadarOriginEventDto(
                origin.eventId(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(origin.title()),
                origin.channelKey()
        );
    }

    private RadarStats computeSingleRadarStats(String userId, RadarRuleDocument radar) {
        return computeSingleRadarStats(userId, radar, Map.of(), dynamicRules());
    }

    private RadarStats computeSingleRadarStats(
            String userId,
            RadarRuleDocument radar,
            Map<String, EventDocument> cachedPassedEvents,
            DynamicRulesSnapshot rules
    ) {
        Query statsQuery = Query.query(Criteria.where("user_id").is(userId)
                .and("radar_id").is(radar.radarId())
                .and("channel_type").is(CHANNEL_IN_APP));
        statsQuery.fields().include("event_id").include("created_at").include("read_at").include("matched_terms");
        List<Document> docs = mongoTemplate.find(statsQuery, Document.class, "delivery_logs");

        Set<String> missingEventIds = new LinkedHashSet<>();
        for (Document doc : docs) {
            String eventId = doc.getString("event_id");
            if (eventId != null && !eventId.isBlank() && !cachedPassedEvents.containsKey(eventId)) {
                missingEventIds.add(eventId);
            }
        }
        Map<String, EventDocument> passedEvents = new HashMap<>(cachedPassedEvents);
        if (!missingEventIds.isEmpty()) {
            eventRepository.findByEventIdInAndSafetyStatus(missingEventIds, SafetyStatus.PASSED.getValue())
                    .stream()
                    .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                    .forEach(e -> passedEvents.putIfAbsent(e.eventId(), e));
        }

        ZoneId shanghaiZone = ZoneId.of("Asia/Shanghai");
        LocalDate today = LocalDate.now(shanghaiZone);
        LocalDate startDate = today.minusDays(ACTIVITY_DAYS - 1L);
        Map<LocalDate, Integer> dailyCounts = new LinkedHashMap<>();
        for (int i = 0; i < ACTIVITY_DAYS; i++) {
            dailyCounts.put(startDate.plusDays(i), 0);
        }

        int total = 0;
        int unread = 0;
        Set<String> seenEventIds = new HashSet<>();
        for (Document doc : docs) {
            String eventId = doc.getString("event_id");
            EventDocument event = eventId != null ? passedEvents.get(eventId) : null;
            if (event == null || isEventHardBlocked(event, rules)
                    || isMatchedTermsBlocked(doc.get("matched_terms"), rules)) {
                continue;
            }
            if (!seenEventIds.add(eventId)) {
                continue;
            }
            total++;
            if (isUnreadLog(doc, radar.lastViewedAt())) {
                unread++;
            }
            Instant createdAt = readInstant(doc.get("created_at"));
            if (createdAt != null) {
                LocalDate day = createdAt.atZone(shanghaiZone).toLocalDate();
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

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
    }

    private static boolean isEventHardBlocked(EventDocument event, DynamicRulesSnapshot rules) {
        if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, event.title(), event.summaryLead())) {
            return true;
        }
        if (event.sourceNames() != null) {
            for (String sourceName : event.sourceNames()) {
                if (BuiltInSensitiveWordGuard.hasHardBlockSignal(sourceName, rules)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isMatchedTermsBlocked(Object rawTerms, DynamicRulesSnapshot rules) {
        if (!(rawTerms instanceof List<?> terms) || terms.isEmpty()) {
            return false;
        }
        for (Object item : terms) {
            if (item != null && BuiltInSensitiveWordGuard.hasHardBlockSignal(item.toString(), rules)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isFeedItemBlocked(
            EventDocument event,
            DeliveryLogDocument log,
            DynamicRulesSnapshot rules
    ) {
        if (isEventHardBlocked(event, rules)) {
            return true;
        }
        if (log.matchedTerms() != null) {
            for (String term : log.matchedTerms()) {
                if (BuiltInSensitiveWordGuard.hasHardBlockSignal(term, rules)) {
                    return true;
                }
            }
        }
        return false;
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
                now,
                1,
                null,
                now,
                now,
                DeliveryLogDocument.CURRENT_SCHEMA_VERSION
        );
        try {
            deliveryLogRepository.save(anchor);
        } catch (DuplicateKeyException ignored) {
            // Idempotent anchor already exists.
        }
    }

    private void publishRadarUpserted(RadarRuleDocument radar) {
        RadarService.publishSyncEvent("radar.upserted", radar, radarSyncPublisher, objectMapper);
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
        return RadarDigestService.toDigestResponse(snapshot, cached);
    }

    static String deriveRadarName(String title) {
        return RadarKeywordExtractor.deriveRadarName(title);
    }

    static String deriveSemanticQuery(String title, String summaryLead) {
        return RadarKeywordExtractor.deriveSemanticQuery(title, summaryLead);
    }

    static List<String> deriveKeywords(EventDocument event) {
        return RadarKeywordExtractor.deriveKeywords(event);
    }

    static boolean isNoiseKeyword(String raw) {
        return RadarKeywordExtractor.isNoiseKeyword(raw);
    }

    private record RadarStats(
            int unreadCount,
            int totalMatchedCount,
            List<RadarActivityPointDto> activity7d
    ) {
    }
}
