package com.pulsehub.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.RadarPatchRequest;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.api.dto.RadarUpsertRequest;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.messaging.RadarSyncPayload;
import com.pulsehub.api.messaging.RadarSyncPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Manages personal topic radar rules and synchronizes changes to {@code pulse:radar_sync}.
 */
@Service
public class RadarService {

    private static final double DEFAULT_MIN_SCORE = 0.62;
    public static final String DEFAULT_DIGEST_SCHEDULE_TIME = "08:00";
    private static final int MAX_EXCLUDE_KEYWORDS = 20;
    private static final int MAX_EXCLUDE_KEYWORD_LEN = 40;
    private static final int MAX_SOURCE_LIST_SIZE = 30;
    private static final int MAX_SOURCE_ITEM_LEN = 80;
    private static final Pattern DIGEST_TIME_PATTERN = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");

    private final RadarRuleRepository radarRuleRepository;
    private final QuotaService quotaService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final RadarSyncPublisher radarSyncPublisher;
    private final ObjectMapper objectMapper;
    private final ComplianceLexiconService complianceLexiconService;
    private final NotificationChannelRepository notificationChannelRepository;
    private final MongoTemplate mongoTemplate;
    private final EffectivePlanService effectivePlanService;

    @Autowired
    public RadarService(
            RadarRuleRepository radarRuleRepository,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            ObjectMapper objectMapper,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider,
            ObjectProvider<NotificationChannelRepository> notificationChannelRepositoryProvider,
            ObjectProvider<MongoTemplate> mongoTemplateProvider,
            ObjectProvider<EffectivePlanService> effectivePlanServiceProvider
    ) {
        this(
                radarRuleRepository,
                quotaService,
                rateLimiter,
                radarSyncPublisher,
                objectMapper,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                notificationChannelRepositoryProvider != null ? notificationChannelRepositoryProvider.getIfAvailable() : null,
                mongoTemplateProvider != null ? mongoTemplateProvider.getIfAvailable() : null,
                effectivePlanServiceProvider != null ? effectivePlanServiceProvider.getIfAvailable() : null
        );
    }

    public RadarService(
            RadarRuleRepository radarRuleRepository,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            ObjectMapper objectMapper
    ) {
        this(radarRuleRepository, quotaService, rateLimiter, radarSyncPublisher, objectMapper,
                (ComplianceLexiconService) null, null, null, null);
    }

    public RadarService(
            RadarRuleRepository radarRuleRepository,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            ObjectMapper objectMapper,
            ComplianceLexiconService complianceLexiconService
    ) {
        this(radarRuleRepository, quotaService, rateLimiter, radarSyncPublisher, objectMapper,
                complianceLexiconService, null, null, null);
    }

    public RadarService(
            RadarRuleRepository radarRuleRepository,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            ObjectMapper objectMapper,
            ComplianceLexiconService complianceLexiconService,
            NotificationChannelRepository notificationChannelRepository,
            MongoTemplate mongoTemplate
    ) {
        this(radarRuleRepository, quotaService, rateLimiter, radarSyncPublisher, objectMapper,
                complianceLexiconService, notificationChannelRepository, mongoTemplate, null);
    }

    public RadarService(
            RadarRuleRepository radarRuleRepository,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            ObjectMapper objectMapper,
            ComplianceLexiconService complianceLexiconService,
            NotificationChannelRepository notificationChannelRepository,
            MongoTemplate mongoTemplate,
            EffectivePlanService effectivePlanService
    ) {
        this.radarRuleRepository = radarRuleRepository;
        this.quotaService = quotaService;
        this.rateLimiter = rateLimiter;
        this.radarSyncPublisher = radarSyncPublisher;
        this.objectMapper = objectMapper;
        this.complianceLexiconService = complianceLexiconService;
        this.notificationChannelRepository = notificationChannelRepository;
        this.mongoTemplate = mongoTemplate;
        this.effectivePlanService = effectivePlanService;
    }

    public RadarResponse createRadar(AuthenticatedUser user, RadarUpsertRequest request) {
        String name = request.name() == null ? "" : request.name().trim();
        String semanticQuery = request.semanticQuery() != null ? request.semanticQuery().trim() : "";
        List<String> keywords = sanitizeList(request.keywords());
        List<String> entities = sanitizeList(request.entities());
        List<String> excludeKeywords = sanitizeAndValidateBoundedList(
                request.excludeKeywords(), MAX_EXCLUDE_KEYWORDS, MAX_EXCLUDE_KEYWORD_LEN, "exclude_keywords"
        );
        List<String> includeSources = sanitizeAndValidateBoundedList(
                request.includeSources(), MAX_SOURCE_LIST_SIZE, MAX_SOURCE_ITEM_LEN, "include_sources"
        );
        List<String> excludeSources = sanitizeAndValidateBoundedList(
                request.excludeSources(), MAX_SOURCE_LIST_SIZE, MAX_SOURCE_ITEM_LEN, "exclude_sources"
        );
        assertRadarRuleNotEmpty(semanticQuery, keywords, entities);
        assertRadarFieldsAllowed(name, semanticQuery, keywords, entities, excludeKeywords);

        List<String> notificationChannelIds = validateNotificationChannelIds(
                user.userId(), sanitizeList(request.notificationChannelIds())
        );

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
        boolean scheduleEnabled = Boolean.TRUE.equals(request.digestScheduleEnabled());
        String scheduleTime = normalizeDigestScheduleTime(request.digestScheduleTime(), DEFAULT_DIGEST_SCHEDULE_TIME);
        RadarRuleDocument doc = new RadarRuleDocument(
                null,
                "rad_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                user.userId(),
                user.userId(),
                name,
                keywords,
                entities,
                excludeKeywords,
                includeSources,
                excludeSources,
                semanticQuery,
                sanitizeList(request.channelKeys()),
                null,
                request.minMatchScore() != null ? request.minMatchScore() : DEFAULT_MIN_SCORE,
                request.enabled() == null || request.enabled(),
                null,
                null,
                null,
                null,
                scheduleEnabled,
                scheduleTime,
                null,
                notificationChannelIds,
                RadarRuleDocument.SYNC_STATUS_PENDING,
                null,
                now,
                now,
                RadarRuleDocument.CURRENT_SCHEMA_VERSION
        );
        RadarRuleDocument saved = radarRuleRepository.save(doc);
        publishSyncEvent("radar.upserted", saved);
        return toResponse(saved);
    }

    public RadarResponse updateRadar(String userId, String radarId, RadarPatchRequest request) {
        RadarRuleDocument existing = radarRuleRepository.findByRadarIdAndUserId(radarId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "radar not found"));

        String name = (request.name() != null && !request.name().isBlank())
                ? request.name().trim()
                : existing.name();
        String semanticQuery = request.semanticQuery() != null
                ? request.semanticQuery().trim()
                : (existing.semanticQuery() != null ? existing.semanticQuery() : "");
        List<String> keywords = request.keywords() != null
                ? sanitizeList(request.keywords())
                : safeList(existing.keywords());
        List<String> entities = request.entities() != null
                ? sanitizeList(request.entities())
                : safeList(existing.entities());
        List<String> excludeKeywords = request.excludeKeywords() != null
                ? sanitizeAndValidateBoundedList(
                        request.excludeKeywords(), MAX_EXCLUDE_KEYWORDS, MAX_EXCLUDE_KEYWORD_LEN, "exclude_keywords")
                : safeList(existing.excludeKeywords());
        List<String> includeSources = request.includeSources() != null
                ? sanitizeAndValidateBoundedList(
                        request.includeSources(), MAX_SOURCE_LIST_SIZE, MAX_SOURCE_ITEM_LEN, "include_sources")
                : safeList(existing.includeSources());
        List<String> excludeSources = request.excludeSources() != null
                ? sanitizeAndValidateBoundedList(
                        request.excludeSources(), MAX_SOURCE_LIST_SIZE, MAX_SOURCE_ITEM_LEN, "exclude_sources")
                : safeList(existing.excludeSources());
        assertRadarRuleNotEmpty(semanticQuery, keywords, entities);
        assertRadarFieldsAllowed(name, semanticQuery, keywords, entities, excludeKeywords);
        List<String> channelKeys = request.channelKeys() != null
                ? sanitizeList(request.channelKeys())
                : safeList(existing.channelKeys());
        List<String> notificationChannelIds = request.notificationChannelIds() != null
                ? validateNotificationChannelIds(userId, sanitizeList(request.notificationChannelIds()))
                : safeList(existing.notificationChannelIds());
        double minScore = request.minMatchScore() != null
                ? request.minMatchScore()
                : existing.minMatchScore();
        boolean enabled = request.enabled() != null ? request.enabled() : existing.enabled();
        boolean scheduleEnabled = request.digestScheduleEnabled() != null
                ? request.digestScheduleEnabled()
                : Boolean.TRUE.equals(existing.digestScheduleEnabled());
        String existingScheduleTime = (existing.digestScheduleTime() != null && !existing.digestScheduleTime().isBlank())
                ? existing.digestScheduleTime()
                : DEFAULT_DIGEST_SCHEDULE_TIME;
        String scheduleTime = request.digestScheduleTime() != null
                ? normalizeDigestScheduleTime(request.digestScheduleTime(), existingScheduleTime)
                : existingScheduleTime;

        boolean matchingCriteriaChanged = request.semanticQuery() != null
                || request.keywords() != null
                || request.entities() != null
                || request.excludeKeywords() != null
                || request.includeSources() != null
                || request.excludeSources() != null
                || request.channelKeys() != null
                || request.minMatchScore() != null
                || request.enabled() != null;
        String nextSyncStatus = matchingCriteriaChanged
                ? RadarRuleDocument.SYNC_STATUS_PENDING
                : existing.effectiveSyncStatus();

        RadarRuleDocument updated = new RadarRuleDocument(
                existing.id(),
                existing.radarId(),
                existing.userId(),
                existing.workspaceId(),
                name,
                keywords,
                entities,
                excludeKeywords,
                includeSources,
                excludeSources,
                semanticQuery,
                channelKeys,
                existing.qdrantPointId(),
                minScore,
                enabled,
                existing.originClusterId(),
                existing.lastViewedAt(),
                existing.lastMatchedAt(),
                existing.latestDigest(),
                scheduleEnabled,
                scheduleTime,
                existing.lastScheduledDigestDay(),
                notificationChannelIds,
                nextSyncStatus,
                matchingCriteriaChanged ? null : existing.lastSyncedAt(),
                existing.createdAt(),
                Instant.now(),
                existing.schemaVersion() != null ? existing.schemaVersion() : RadarRuleDocument.CURRENT_SCHEMA_VERSION
        );
        RadarRuleDocument saved = radarRuleRepository.save(updated);
        publishSyncEvent("radar.upserted", saved);
        return toResponse(saved);
    }

    public void deleteRadar(String userId, String radarId) {
        RadarRuleDocument existing = radarRuleRepository.findByRadarIdAndUserId(radarId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "radar not found"));
        radarRuleRepository.delete(existing);
        if (mongoTemplate != null) {
            Query orphanQuery = Query.query(Criteria.where("user_id").is(userId).and("radar_id").is(radarId));
            mongoTemplate.remove(orphanQuery, "delivery_logs");
            mongoTemplate.remove(orphanQuery, "radar_digests");
        }
        publishSyncEvent("radar.deleted", existing);
    }

    private void publishSyncEvent(String eventType, RadarRuleDocument radar) {
        publishSyncEvent(eventType, radar, radarSyncPublisher, objectMapper);
    }

    static void publishSyncEvent(
            String eventType,
            RadarRuleDocument radar,
            RadarSyncPublisher publisher,
            ObjectMapper mapper
    ) {
        RadarSyncPayload payload = new RadarSyncPayload(
                radar.radarId(),
                radar.userId(),
                radar.name(),
                radar.semanticQuery() != null ? radar.semanticQuery() : "",
                safeList(radar.keywords()),
                safeList(radar.entities()),
                safeList(radar.channelKeys()),
                radar.minMatchScore(),
                "radar.deleted".equals(eventType) ? false : radar.enabled(),
                safeList(radar.excludeKeywords()),
                safeList(radar.includeSources()),
                safeList(radar.excludeSources())
        );
        try {
            String payloadJson = mapper.writeValueAsString(payload);
            publisher.publishRadarSync(StreamEnvelope.radarSync(eventType, null, payloadJson));
        } catch (JsonProcessingException ex) {
            throw new PulseHubException(ErrorCode.INTERNAL_ERROR, "failed to serialize radar sync payload", ex);
        }
    }

    private void assertRadarRuleNotEmpty(String semanticQuery, List<String> keywords, List<String> entities) {
        boolean hasSemantic = semanticQuery != null && !semanticQuery.isBlank();
        boolean hasKeywords = keywords != null && !keywords.isEmpty();
        boolean hasEntities = entities != null && !entities.isEmpty();
        if (!hasSemantic && !hasKeywords && !hasEntities) {
            throw new PulseHubException(ErrorCode.RADAR_RULE_EMPTY);
        }
    }

    private List<String> validateNotificationChannelIds(String userId, List<String> channelIds) {
        if (channelIds == null || channelIds.isEmpty() || notificationChannelRepository == null) {
            return channelIds == null ? List.of() : channelIds;
        }
        Set<String> ownedIds = notificationChannelRepository
                .findByUserIdAndEnabledTrueOrderByCreatedAtAsc(userId)
                .stream()
                .map(NotificationChannelDocument::channelConfigId)
                .collect(Collectors.toSet());
        for (String channelId : channelIds) {
            if (!ownedIds.contains(channelId)) {
                throw new PulseHubException(
                        ErrorCode.BAD_REQUEST,
                        "无效或已停用的通知渠道 ID: " + channelId
                );
            }
        }
        return channelIds;
    }

    private void assertRadarFieldsAllowed(
            String name,
            String semanticQuery,
            List<String> keywords,
            List<String> entities,
            List<String> excludeKeywords
    ) {
        assertAllowed(name, "雷达名称");
        assertAllowed(semanticQuery, "语义描述");
        if (keywords != null) {
            for (String kw : keywords) {
                assertAllowed(kw, "关键词");
            }
        }
        if (entities != null) {
            for (String ent : entities) {
                assertAllowed(ent, "关注实体");
            }
        }
        if (excludeKeywords != null) {
            for (String kw : excludeKeywords) {
                assertAllowed(kw, "排除关键词");
            }
        }
    }

    private void assertAllowed(String text, String fieldLabel) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (complianceLexiconService != null) {
            complianceLexiconService.assertTextAllowed(text, fieldLabel);
        } else if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(text)) {
            throw new PulseHubException(
                    ErrorCode.CONTENT_MODERATION_BLOCKED,
                    "输入内容「" + fieldLabel + "」包含受限或违规词汇，请修改后重试"
            );
        }
    }

    private static List<String> sanitizeList(List<String> items) {
        if (items == null) {
            return List.of();
        }
        return items.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }

    private static List<String> sanitizeAndValidateBoundedList(
            List<String> items,
            int maxSize,
            int maxItemLen,
            String fieldName
    ) {
        List<String> sanitized = sanitizeList(items);
        if (sanitized.size() > maxSize) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    fieldName + " cannot exceed " + maxSize + " items"
            );
        }
        for (String item : sanitized) {
            if (item.length() > maxItemLen) {
                throw new PulseHubException(
                        ErrorCode.BAD_REQUEST,
                        fieldName + " item cannot exceed " + maxItemLen + " characters"
                );
            }
        }
        return sanitized;
    }

    private static List<String> safeList(List<String> items) {
        return items == null ? List.of() : items;
    }

    private static String normalizeDigestScheduleTime(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        if (!DIGEST_TIME_PATTERN.matcher(trimmed).matches()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "digest_schedule_time must be HH:mm (00:00-23:59)");
        }
        return trimmed;
    }

    public static RadarResponse toResponse(RadarRuleDocument doc) {
        return toResponse(doc, 0, 0);
    }

    public static RadarResponse toResponse(RadarRuleDocument doc, int unreadCount, int totalMatchedCount) {
        RadarRuleDocument.RadarDigestSnapshot digest = doc.latestDigest();
        String scheduleTime = (doc.digestScheduleTime() != null && !doc.digestScheduleTime().isBlank())
                ? doc.digestScheduleTime()
                : DEFAULT_DIGEST_SCHEDULE_TIME;
        String safeName = BuiltInSensitiveWordGuard.sanitizeLeaderNames(doc.name());
        String safeSemanticQuery = BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                doc.semanticQuery() != null ? doc.semanticQuery() : ""
        );
        List<String> safeKeywords = safeList(doc.keywords()).stream()
                .map(BuiltInSensitiveWordGuard::sanitizeLeaderNames)
                .toList();
        List<String> safeEntities = safeList(doc.entities()).stream()
                .map(BuiltInSensitiveWordGuard::sanitizeLeaderNames)
                .toList();
        List<String> safeExcludeKeywords = safeList(doc.excludeKeywords()).stream()
                .map(BuiltInSensitiveWordGuard::sanitizeLeaderNames)
                .toList();
        return new RadarResponse(
                doc.radarId(),
                safeName,
                safeSemanticQuery,
                safeKeywords,
                safeEntities,
                safeExcludeKeywords,
                safeList(doc.includeSources()),
                safeList(doc.excludeSources()),
                safeList(doc.channelKeys()),
                doc.minMatchScore(),
                doc.enabled(),
                doc.originClusterId(),
                doc.lastViewedAt(),
                doc.lastMatchedAt(),
                unreadCount,
                totalMatchedCount,
                digest != null ? digest.summary() : null,
                digest != null ? digest.generatedAt() : null,
                safeList(doc.notificationChannelIds()),
                doc.effectiveSyncStatus(),
                doc.lastSyncedAt(),
                Boolean.TRUE.equals(doc.digestScheduleEnabled()),
                scheduleTime,
                doc.lastScheduledDigestDay(),
                doc.createdAt(),
                doc.updatedAt()
        );
    }
}
