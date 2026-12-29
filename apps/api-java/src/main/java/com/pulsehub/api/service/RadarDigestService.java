package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.RadarDigestArchiveResponse;
import com.pulsehub.api.api.dto.RadarDigestArchiveResponse.RadarDigestArchiveItem;
import com.pulsehub.api.api.dto.RadarDigestDeliverResponse;
import com.pulsehub.api.api.dto.RadarDigestKeyChangeDto;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.EditorialTextUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarDigestDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.notification.ExternalNotificationDispatcher;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.bson.Document;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Consolidates radar AI stage digest generation, cache-hit evaluation,
 * Fail-Closed event resolution, and idempotent multi-channel digest delivery.
 */
@Service
public class RadarDigestService {

    private static final String CHANNEL_IN_APP = "in_app";
    private static final int MAX_DIGEST_EVENTS = 12;

    private final RadarRuleRepository radarRuleRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EventRepository eventRepository;
    private final NotificationChannelRepository channelRepository;
    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final QuotaService quotaService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final AiRpcClient aiRpcClient;
    private final ExternalNotificationDispatcher dispatcher;
    private final PulseHubProperties properties;
    private final ComplianceLexiconService complianceLexiconService;
    private final EffectivePlanService effectivePlanService;

    @Autowired
    public RadarDigestService(
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            UserRepository userRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            AiRpcClient aiRpcClient,
            ExternalNotificationDispatcher dispatcher,
            PulseHubProperties properties,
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
                aiRpcClient,
                dispatcher,
                properties,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                effectivePlanServiceProvider != null ? effectivePlanServiceProvider.getIfAvailable() : null
        );
    }

    public RadarDigestService(
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            UserRepository userRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            AiRpcClient aiRpcClient,
            ExternalNotificationDispatcher dispatcher,
            PulseHubProperties properties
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
                aiRpcClient,
                dispatcher,
                properties,
                (ComplianceLexiconService) null,
                (EffectivePlanService) null
        );
    }

    public RadarDigestService(
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            UserRepository userRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            AiRpcClient aiRpcClient,
            ExternalNotificationDispatcher dispatcher,
            PulseHubProperties properties,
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
                aiRpcClient,
                dispatcher,
                properties,
                complianceLexiconService,
                null
        );
    }

    public RadarDigestService(
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            UserRepository userRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            AiRpcClient aiRpcClient,
            ExternalNotificationDispatcher dispatcher,
            PulseHubProperties properties,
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
        this.aiRpcClient = aiRpcClient;
        this.dispatcher = dispatcher;
        this.properties = properties;
        this.complianceLexiconService = complianceLexiconService;
        this.effectivePlanService = effectivePlanService;
    }

    public RadarDigestArchiveResponse listDigestArchive(AuthenticatedUser user, String radarId, int requestedLimit) {
        requireOwnedRadar(user.userId(), radarId);
        int limit = requestedLimit <= 0 ? 20 : Math.min(requestedLimit, 50);

        Query query = Query.query(Criteria.where("user_id").is(user.userId())
                        .and("radar_id").is(radarId))
                .with(Sort.by(Sort.Order.desc("created_at")))
                .limit(limit);
        List<RadarDigestDocument> docs = mongoTemplate.find(query, RadarDigestDocument.class);
        if (docs == null || docs.isEmpty()) {
            return new RadarDigestArchiveResponse(List.of(), 0L);
        }

        Set<String> allEventIds = new LinkedHashSet<>();
        for (RadarDigestDocument doc : docs) {
            if (doc.sourceEventIds() != null) {
                for (String eventId : doc.sourceEventIds()) {
                    if (eventId != null && !eventId.isBlank()) {
                        allEventIds.add(eventId);
                    }
                }
            }
        }
        DynamicRulesSnapshot rules = dynamicRules();
        Map<String, EventDocument> passedEvents = allEventIds.isEmpty()
                ? Map.of()
                : eventRepository.findByEventIdInAndSafetyStatus(allEventIds, SafetyStatus.PASSED.getValue())
                        .stream()
                        .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                        .collect(Collectors.toMap(EventDocument::eventId, e -> e, (a, b) -> a));

        List<RadarDigestArchiveItem> items = new java.util.ArrayList<>();
        for (RadarDigestDocument doc : docs) {
            // Fail-Closed: exclude any archived digest referencing missing, unpassed, or hard-blocked events.
            boolean referencesBlockedEvent = false;
            if (doc.sourceEventIds() != null && !doc.sourceEventIds().isEmpty()) {
                for (String eventId : doc.sourceEventIds()) {
                    EventDocument event = passedEvents.get(eventId);
                    if (event == null || BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                            rules, event.title(), event.summaryLead())) {
                        referencesBlockedEvent = true;
                        break;
                    }
                }
            }
            if (referencesBlockedEvent || BuiltInSensitiveWordGuard.hasHardBlockSignal(doc.summary(), rules)) {
                continue;
            }
            List<RadarDigestKeyChangeDto> keyChanges = doc.keyChanges() == null
                    ? List.of()
                    : doc.keyChanges().stream()
                            .filter(kc -> kc != null && !BuiltInSensitiveWordGuard.hasHardBlockSignal(kc.fact(), rules))
                            .map(kc -> new RadarDigestKeyChangeDto(
                                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(kc.fact()),
                                    kc.eventId(),
                                    kc.citeId()
                            ))
                            .toList();
            List<CitationDto> citations = doc.citations() == null
                    ? List.of()
                    : doc.citations().stream()
                            .filter(c -> c != null && !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                                    rules, c.sourceName(), c.title(), c.verbatimQuote()))
                            .map(c -> new CitationDto(
                                    c.citeId(),
                                    c.articleId(),
                                    c.url(),
                                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.sourceName()),
                                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.title()),
                                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.verbatimQuote()),
                                    c.resolvedEventId()
                            ))
                            .toList();
            items.add(new RadarDigestArchiveItem(
                    doc.digestId(),
                    doc.radarId(),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(doc.summary()),
                    keyChanges,
                    citations,
                    doc.coveredEventCount(),
                    doc.sourceEventIds() != null ? doc.sourceEventIds() : List.of(),
                    doc.model(),
                    doc.createdAt()
            ));
        }
        return new RadarDigestArchiveResponse(List.copyOf(items), items.size());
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
        // Exact set equality prevents stale cached digests that still reference blocked/removed events.
        RadarRuleDocument.RadarDigestSnapshot latest = radar.latestDigest();
        if (!force && latest != null && latest.sourceEventIds() != null
                && new HashSet<>(latest.sourceEventIds()).equals(new HashSet<>(passedEventIds))) {
            return toDigestResponse(latest, true, dynamicRules());
        }

        rateLimiter.checkAllowed(RateLimitPolicies.RADAR_DIGEST, user.userId());
        String effectivePlanTier = effectivePlanService != null
                ? effectivePlanService.resolvePlanTier(user.userId(), user.planTier())
                : user.planTier();
        quotaService.consume(user.userId(), effectivePlanTier, QuotaMetric.RADAR_DIGESTS);

        RadarDigestResponse generated = aiRpcClient.requestRadarDigest(new AiRpcClient.RadarDigestRpcRequest(
                user.userId(),
                radar.radarId(),
                radar.name(),
                radar.semanticQuery() != null ? radar.semanticQuery() : "",
                passedEventIds,
                force,
                null
        ));
        return sanitizeDigestResponse(generated, dynamicRules());
    }

    public RadarDigestDeliverResponse deliverDigestForUser(AuthenticatedUser user, String radarId) {
        RadarRuleDocument radar = requireOwnedRadar(user.userId(), radarId);
        rateLimiter.checkAllowed(RateLimitPolicies.RADAR_DIGEST, user.userId());
        return deliverDigestToChannels(radar, true);
    }

    public RadarDigestDeliverResponse deliverDigestToChannels(RadarRuleDocument radar, boolean forceGenerate) {
        List<String> passedEventIds = resolvePassedRadarEventIds(radar.userId(), radar, MAX_DIGEST_EVENTS);
        if (passedEventIds.isEmpty()) {
            if (!forceGenerate) {
                return new RadarDigestDeliverResponse(0, 0, null);
            }
            throw new PulseHubException(
                    ErrorCode.NO_PASSED_EVENTS,
                    "这个追踪主题暂时还没有匹配到新动态，待有新进展后再来推送主题简报"
            );
        }

        UserDocument owner = userRepository.findByUserId(radar.userId()).orElse(null);
        if (owner == null || !"active".equals(owner.status())) {
            if (!forceGenerate) {
                return new RadarDigestDeliverResponse(0, 0, null);
            }
            throw new PulseHubException(ErrorCode.FORBIDDEN, "account is inactive");
        }
        String planTier = effectivePlanService != null
                ? effectivePlanService.resolveFromUser(owner).planTier()
                : (EffectivePlanService.EffectivePlan.of(owner.planTier(), owner.planExpiresAt()).isExpiredAt(Instant.now())
                        ? EffectivePlanService.PLAN_FREE
                        : (owner.planTier() != null ? owner.planTier() : EffectivePlanService.PLAN_FREE));

        RadarRuleDocument.RadarDigestSnapshot latest = radar.latestDigest();
        RadarDigestResponse digest;
        if (!forceGenerate && latest != null && latest.sourceEventIds() != null
                && new HashSet<>(latest.sourceEventIds()).equals(new HashSet<>(passedEventIds))) {
            digest = toDigestResponse(latest, true, dynamicRules());
        } else {
            quotaService.consume(radar.userId(), planTier, QuotaMetric.RADAR_DIGESTS);
            digest = sanitizeDigestResponse(aiRpcClient.requestRadarDigest(new AiRpcClient.RadarDigestRpcRequest(
                    radar.userId(),
                    radar.radarId(),
                    radar.name(),
                    radar.semanticQuery() != null ? radar.semanticQuery() : "",
                    passedEventIds,
                    forceGenerate,
                    null
            )), dynamicRules());
        }

        List<String> scopedExternalIds = radar.notificationChannelIds();
        boolean restrictExternal = scopedExternalIds != null && !scopedExternalIds.isEmpty();
        List<NotificationChannelDocument> externalChannels = channelRepository
                .findByUserIdAndEnabledTrueOrderByCreatedAtAsc(radar.userId())
                .stream()
                .filter(c -> !CHANNEL_IN_APP.equals(c.channelType()))
                .filter(c -> !restrictExternal || scopedExternalIds.contains(c.channelConfigId()))
                .toList();

        if (externalChannels.isEmpty()) {
            return new RadarDigestDeliverResponse(0, 0, digest);
        }

        String today = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
        String messageText = formatDigestMessage(radar, digest);
        String primaryEventId = (digest.sourceEventIds() != null && !digest.sourceEventIds().isEmpty())
                ? digest.sourceEventIds().get(0)
                : radar.originClusterId();
        String cleanSummary = EditorialTextUtils.stripInlineCitations(digest.summary());

        int deliveredCount = 0;
        int skippedCount = 0;

        for (NotificationChannelDocument channel : externalChannels) {
            String idempotencyKey = forceGenerate
                    ? "digest_manual:" + radar.radarId() + ":"
                            + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
                            + ":" + channel.channelType() + ":" + channel.channelConfigId()
                    : "digest:" + radar.radarId() + ":" + today
                            + ":" + channel.channelType() + ":" + channel.channelConfigId();

            if (!forceGenerate && deliveryLogRepository.existsByIdempotencyKey(idempotencyKey)) {
                skippedCount++;
                continue;
            }

            try {
                quotaService.consume(radar.userId(), planTier, QuotaMetric.WEBHOOK_PUSHES);
            } catch (PulseHubException ex) {
                if (ex.getErrorCode() == ErrorCode.QUOTA_EXCEEDED) {
                    saveDigestDeliveryLog(idempotencyKey, radar, primaryEventId, cleanSummary,
                            channel, "skipped", 0, "webhook_pushes quota exceeded", null);
                    skippedCount++;
                    continue;
                }
                throw ex;
            }

            ExternalNotificationDispatcher.DispatchResult result = dispatcher.dispatch(
                    channel,
                    "【PulseHub 每日追踪简报】" + safeRadarName(radar.name()),
                    messageText,
                    "encrypted target decrypt failed",
                    "missing encrypted target"
            );

            saveDigestDeliveryLog(
                    idempotencyKey,
                    radar,
                    primaryEventId,
                    cleanSummary,
                    channel,
                    result.delivered() ? "sent" : "failed",
                    1,
                    result.errorMessage(),
                    result.delivered() ? Instant.now() : null
            );
            if (result.delivered()) {
                deliveredCount++;
            } else {
                skippedCount++;
            }
        }

        return new RadarDigestDeliverResponse(deliveredCount, skippedCount, digest);
    }

    public List<String> resolvePassedRadarEventIds(String userId, RadarRuleDocument radar, int maxEvents) {
        Query logQuery = Query.query(Criteria.where("user_id").is(userId)
                        .and("radar_id").is(radar.radarId())
                        .and("channel_type").is(CHANNEL_IN_APP))
                .with(Sort.by(Sort.Order.desc("created_at")))
                .limit(Math.max(maxEvents * 2, 30));
        logQuery.fields().include("event_id").include("match_score");

        List<Document> logDocs = mongoTemplate.find(logQuery, Document.class, "delivery_logs");
        List<String> orderedCandidateIds = rankCandidateEventIdsByMatchScore(logDocs, radar.originClusterId());
        if (orderedCandidateIds.isEmpty()) {
            return List.of();
        }

        DynamicRulesSnapshot rules = dynamicRules();
        Set<String> passedSet = eventRepository
                .findByEventIdInAndSafetyStatus(orderedCandidateIds, SafetyStatus.PASSED.getValue())
                .stream()
                .filter(e -> SafetyStatus.isPassed(e.safetyStatus())
                        && !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, e.title(), e.summaryLead()))
                .map(EventDocument::eventId)
                .collect(Collectors.toSet());

        return orderedCandidateIds.stream()
                .filter(passedSet::contains)
                .limit(maxEvents)
                .toList();
    }

    /**
     * Deduplicates {@code delivery_logs} rows (ordered {@code created_at DESC}) by {@code event_id},
     * retaining each event's highest numeric {@code match_score} (missing/null/non-numeric -> {@code 0.0})
     * and earliest-seen recency index, then sorts by {@code match_score DESC, firstSeenOrder ASC}.
     */
    static List<String> rankCandidateEventIdsByMatchScore(List<Document> logDocs, String fallbackEventId) {
        Map<String, RankedCandidate> byEventId = new LinkedHashMap<>();
        int order = 0;
        if (logDocs != null) {
            for (Document doc : logDocs) {
                if (doc == null) {
                    continue;
                }
                String rawId = doc.getString("event_id");
                if (rawId == null || rawId.isBlank()) {
                    continue;
                }
                String eventId = rawId.trim();
                double score = parseMatchScore(doc.get("match_score"));
                RankedCandidate existing = byEventId.get(eventId);
                if (existing == null) {
                    byEventId.put(eventId, new RankedCandidate(eventId, score, order++));
                } else if (score > existing.score()) {
                    byEventId.put(eventId, new RankedCandidate(eventId, score, existing.firstSeenOrder()));
                }
            }
        }
        if (fallbackEventId != null && !fallbackEventId.isBlank()) {
            String trimmedFallback = fallbackEventId.trim();
            byEventId.putIfAbsent(trimmedFallback, new RankedCandidate(trimmedFallback, 0.0, order));
        }
        if (byEventId.isEmpty()) {
            return List.of();
        }
        return byEventId.values().stream()
                .sorted(Comparator
                        .comparingDouble(RankedCandidate::score).reversed()
                        .thenComparingInt(RankedCandidate::firstSeenOrder))
                .map(RankedCandidate::eventId)
                .toList();
    }

    private static double parseMatchScore(Object raw) {
        if (raw instanceof Number n) {
            double value = n.doubleValue();
            return Double.isFinite(value) ? value : 0.0;
        }
        if (raw instanceof String s) {
            try {
                double value = Double.parseDouble(s.trim());
                return Double.isFinite(value) ? value : 0.0;
            } catch (NumberFormatException ignored) {
                return 0.0;
            }
        }
        return 0.0;
    }

    private record RankedCandidate(String eventId, double score, int firstSeenOrder) {
    }

    public static RadarDigestResponse toDigestResponse(
            RadarRuleDocument.RadarDigestSnapshot snapshot,
            boolean cached
    ) {
        return toDigestResponse(snapshot, cached, DynamicRulesSnapshot.EMPTY);
    }

    public static RadarDigestResponse toDigestResponse(
            RadarRuleDocument.RadarDigestSnapshot snapshot,
            boolean cached,
            DynamicRulesSnapshot rules
    ) {
        DynamicRulesSnapshot effectiveRules = rules != null ? rules : DynamicRulesSnapshot.EMPTY;
        if (BuiltInSensitiveWordGuard.hasHardBlockSignal(snapshot.summary(), effectiveRules)) {
            return new RadarDigestResponse(
                    snapshot.digestId(),
                    "该简报涉及受限内容，暂不展示。",
                    List.of(),
                    List.of(),
                    0,
                    List.of(),
                    cached,
                    snapshot.generatedAt()
            );
        }
        List<RadarDigestKeyChangeDto> keyChanges = snapshot.keyChanges() == null
                ? List.of()
                : snapshot.keyChanges().stream()
                        .filter(kc -> kc != null && !BuiltInSensitiveWordGuard.hasHardBlockSignal(kc.fact(), effectiveRules))
                        .map(kc -> new RadarDigestKeyChangeDto(
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(kc.fact()),
                                kc.eventId(),
                                kc.citeId()
                        ))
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
                        .filter(c -> c != null && !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                                effectiveRules, c.sourceName(), c.title(), c.verbatimQuote()))
                        .map(c -> {
                            String resolvedEventId = c.resolvedEventId();
                            if (resolvedEventId == null && c.citeId() != null) {
                                resolvedEventId = keyChangeEventByCiteId.get(c.citeId());
                            }
                            return new CitationDto(
                                    c.citeId(),
                                    c.articleId(),
                                    c.url(),
                                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.sourceName()),
                                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.title()),
                                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.verbatimQuote()),
                                    resolvedEventId
                            );
                        })
                        .toList();
        return new RadarDigestResponse(
                snapshot.digestId(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(snapshot.summary()),
                keyChanges,
                citations,
                snapshot.coveredEventCount(),
                snapshot.sourceEventIds() != null ? snapshot.sourceEventIds() : List.of(),
                cached,
                snapshot.generatedAt()
        );
    }

    private static RadarDigestResponse sanitizeDigestResponse(
            RadarDigestResponse response,
            DynamicRulesSnapshot rules
    ) {
        if (response == null) {
            return null;
        }
        DynamicRulesSnapshot effectiveRules = rules != null ? rules : DynamicRulesSnapshot.EMPTY;
        if (BuiltInSensitiveWordGuard.hasHardBlockSignal(response.summary(), effectiveRules)) {
            return new RadarDigestResponse(
                    response.digestId(),
                    "该简报涉及受限内容，暂不展示。",
                    List.of(),
                    List.of(),
                    0,
                    List.of(),
                    response.cached(),
                    response.generatedAt()
            );
        }
        List<RadarDigestKeyChangeDto> keyChanges = response.keyChanges() == null
                ? List.of()
                : response.keyChanges().stream()
                        .filter(kc -> kc != null && !BuiltInSensitiveWordGuard.hasHardBlockSignal(kc.fact(), effectiveRules))
                        .map(kc -> new RadarDigestKeyChangeDto(
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(kc.fact()),
                                kc.eventId(),
                                kc.citeId()
                        ))
                        .toList();
        List<CitationDto> citations = response.citations() == null
                ? List.of()
                : response.citations().stream()
                        .filter(c -> c != null && !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                                effectiveRules, c.sourceName(), c.title(), c.verbatimQuote()))
                        .map(c -> new CitationDto(
                                c.citeId(),
                                c.articleId(),
                                c.url(),
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.sourceName()),
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.title()),
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.verbatimQuote()),
                                c.eventId()
                        ))
                        .toList();
        return new RadarDigestResponse(
                response.digestId(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(response.summary()),
                keyChanges,
                citations,
                response.coveredEventCount(),
                response.sourceEventIds() != null ? response.sourceEventIds() : List.of(),
                response.cached(),
                response.generatedAt()
        );
    }

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
    }

    private String safeRadarName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "追踪主题";
        }
        if (BuiltInSensitiveWordGuard.hasHardBlockSignal(rawName, dynamicRules())) {
            return "追踪主题";
        }
        return BuiltInSensitiveWordGuard.sanitizeLeaderNames(rawName);
    }

    private RadarRuleDocument requireOwnedRadar(String userId, String radarId) {
        return radarRuleRepository.findByRadarIdAndUserId(radarId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "radar not found"));
    }

    private void saveDigestDeliveryLog(
            String idempotencyKey,
            RadarRuleDocument radar,
            String primaryEventId,
            String cleanSummary,
            NotificationChannelDocument channel,
            String status,
            int attemptCount,
            String errorMessage,
            Instant sentAt
    ) {
        try {
            deliveryLogRepository.save(new DeliveryLogDocument(
                    null,
                    "dlv_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                    idempotencyKey,
                    radar.userId(),
                    radar.radarId(),
                    radar.name(),
                    primaryEventId,
                    "【每日追踪简报】" + radar.name(),
                    cleanSummary,
                    "digest",
                    channel.channelType(),
                    channel.channelConfigId(),
                    1.0,
                    List.of(),
                    status,
                    null,
                    attemptCount,
                    errorMessage,
                    sentAt,
                    Instant.now(),
                    DeliveryLogDocument.CURRENT_SCHEMA_VERSION
            ));
        } catch (DuplicateKeyException ignored) {
            // Concurrent duplicate already recorded
        }
    }

    private String formatDigestMessage(RadarRuleDocument radar, RadarDigestResponse digest) {
        StringBuilder sb = new StringBuilder();
        sb.append("【PulseHub 脉络智汇 · 每日追踪简报】\n");
        sb.append("追踪主题：").append(safeRadarName(radar.name())).append("\n");
        String cleanSummary = EditorialTextUtils.stripInlineCitations(digest.summary());
        if (cleanSummary != null && !cleanSummary.isBlank()) {
            sb.append("简报摘要：").append(cleanSummary).append("\n");
        }
        if (digest.keyChanges() != null && !digest.keyChanges().isEmpty()) {
            sb.append("关键变化：\n");
            int count = 0;
            for (RadarDigestKeyChangeDto change : digest.keyChanges()) {
                if (count >= 5) {
                    break;
                }
                String cleanFact = EditorialTextUtils.stripInlineCitations(change.fact());
                if (cleanFact != null && !cleanFact.isBlank()) {
                    count++;
                    sb.append(count).append(". ").append(cleanFact).append("\n");
                }
            }
        }
        sb.append("查看工作台：").append(properties.webBaseUrl()).append("/radars");
        return sb.toString();
    }
}
