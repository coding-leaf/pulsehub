package com.pulsehub.api.service;

import com.mongodb.client.result.UpdateResult;
import com.pulsehub.api.api.dto.AdminEventBlockPayload;
import com.pulsehub.api.api.dto.AdminEventBlockRequest;
import com.pulsehub.api.api.dto.AdminUserItem;
import com.pulsehub.api.api.dto.AdminUserPageResponse;
import com.pulsehub.api.api.dto.AdminUserPatchRequest;
import com.pulsehub.api.api.dto.AdminUserRevokeSessionsPayload;
import com.pulsehub.api.api.dto.AdminUserRevokeSessionsRequest;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.PlanOrderDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.OpsCommandPublisher;
import com.pulsehub.api.messaging.OpsCommandPublisher.PublishedOpsCommand;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.repository.PlanOrderRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthSessionService;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Administrative governance operations for irreversible emergency content blocking
 * and user lifecycle management (filtering, status/role/plan updates, and 0ms session revocation).
 */
@Service
public class AdminGovernanceService {

    private static final Logger log = LoggerFactory.getLogger(AdminGovernanceService.class);
    private static final Duration CACHE_VERSION_TTL = Duration.ofHours(24);
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_NOTE_LENGTH = 200;

    public static final Set<String> VALID_BLOCK_REASONS = Set.of(
            "manual_block",
            "financial_advice",
            "stock_recommendation",
            "sensitive_topic",
            "policy_restricted"
    );
    private static final Set<String> VALID_USER_STATUSES = Set.of("active", "disabled");
    private static final Set<String> VALID_USER_ROLES = Set.of("user", "admin");
    private static final Set<String> VALID_PLAN_TIERS = Set.of("beta_free", "pro");

    private final MongoTemplate mongoTemplate;
    private final UserRepository userRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final AuthSessionService authSessionService;
    private final StringRedisTemplate redisTemplate;
    private final OpsCommandPublisher opsCommandPublisher;
    private final AdminAuditLogService auditLogService;
    private final EffectivePlanService effectivePlanService;
    private final PlanOrderRepository planOrderRepository;

    @Autowired
    public AdminGovernanceService(
            MongoTemplate mongoTemplate,
            UserRepository userRepository,
            RadarRuleRepository radarRuleRepository,
            AuthSessionService authSessionService,
            StringRedisTemplate redisTemplate,
            OpsCommandPublisher opsCommandPublisher,
            AdminAuditLogService auditLogService,
            ObjectProvider<EffectivePlanService> effectivePlanServiceProvider,
            ObjectProvider<PlanOrderRepository> planOrderRepositoryProvider
    ) {
        this(
                mongoTemplate,
                userRepository,
                radarRuleRepository,
                authSessionService,
                redisTemplate,
                opsCommandPublisher,
                auditLogService,
                effectivePlanServiceProvider != null ? effectivePlanServiceProvider.getIfAvailable() : null,
                planOrderRepositoryProvider != null ? planOrderRepositoryProvider.getIfAvailable() : null
        );
    }

    public AdminGovernanceService(
            MongoTemplate mongoTemplate,
            UserRepository userRepository,
            RadarRuleRepository radarRuleRepository,
            AuthSessionService authSessionService,
            StringRedisTemplate redisTemplate,
            OpsCommandPublisher opsCommandPublisher,
            AdminAuditLogService auditLogService
    ) {
        this(
                mongoTemplate,
                userRepository,
                radarRuleRepository,
                authSessionService,
                redisTemplate,
                opsCommandPublisher,
                auditLogService,
                (EffectivePlanService) null,
                (PlanOrderRepository) null
        );
    }

    public AdminGovernanceService(
            MongoTemplate mongoTemplate,
            UserRepository userRepository,
            RadarRuleRepository radarRuleRepository,
            AuthSessionService authSessionService,
            StringRedisTemplate redisTemplate,
            OpsCommandPublisher opsCommandPublisher,
            AdminAuditLogService auditLogService,
            EffectivePlanService effectivePlanService,
            PlanOrderRepository planOrderRepository
    ) {
        this.mongoTemplate = mongoTemplate;
        this.userRepository = userRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.authSessionService = authSessionService;
        this.redisTemplate = redisTemplate;
        this.opsCommandPublisher = opsCommandPublisher;
        this.auditLogService = auditLogService;
        this.effectivePlanService = effectivePlanService;
        this.planOrderRepository = planOrderRepository;
    }

    public AdminEventBlockPayload blockEvent(String eventId, AdminEventBlockRequest request, AdminActor actor) {
        String normalizedId = requireNonBlank(eventId, "event_id");
        String reason = resolveBlockReason(request != null ? request.reason() : null);
        String note = normalizeOptionalText(request != null ? request.note() : null, "note");

        Document clusterDoc = mongoTemplate.findOne(
                Query.query(Criteria.where("cluster_id").is(normalizedId)),
                Document.class,
                "event_clusters"
        );
        Document eventDoc = mongoTemplate.findOne(
                Query.query(new Criteria().orOperator(
                        Criteria.where("event_id").is(normalizedId),
                        Criteria.where("cluster_id").is(normalizedId)
                )),
                Document.class,
                "events"
        );

        if (clusterDoc == null && eventDoc == null) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND, "event not found");
        }

        String clusterId = firstNonBlank(
                clusterDoc != null ? asString(clusterDoc.get("cluster_id")) : null,
                eventDoc != null ? asString(eventDoc.get("cluster_id")) : null,
                normalizedId
        );
        String resolvedEventId = firstNonBlank(
                eventDoc != null ? asString(eventDoc.get("event_id")) : null,
                clusterId
        );
        String channelKey = firstNonBlank(
                clusterDoc != null ? asString(clusterDoc.get("channel_key")) : null,
                eventDoc != null ? asString(eventDoc.get("channel_key")) : null
        );

        String blockedStatus = SafetyStatus.BLOCKED.getValue();
        String prevClusterSafety = clusterDoc != null ? asString(clusterDoc.get("safety_status")) : "absent";
        String prevEventSafety = eventDoc != null ? asString(eventDoc.get("safety_status")) : "absent";
        boolean alreadyBlocked = (clusterDoc == null || blockedStatus.equals(prevClusterSafety))
                && (eventDoc == null || blockedStatus.equals(prevEventSafety));

        Date nowDate = Date.from(Instant.now());

        mongoTemplate.updateMulti(
                Query.query(Criteria.where("cluster_id").is(clusterId)),
                new Update()
                        .set("safety_status", blockedStatus)
                        .set("summary_status", blockedStatus)
                        .set("safety_reason", reason)
                        .set("updated_at", nowDate),
                "event_clusters"
        );
        mongoTemplate.updateMulti(
                Query.query(new Criteria().orOperator(
                        Criteria.where("event_id").is(resolvedEventId),
                        Criteria.where("cluster_id").is(clusterId)
                )),
                new Update()
                        .set("safety_status", blockedStatus)
                        .set("updated_at", nowDate),
                "events"
        );
        List<String> articleIds = extractStringList(clusterDoc != null ? clusterDoc.get("article_ids") : null);
        Criteria rawArticleCriteria = articleIds.isEmpty()
                ? Criteria.where("cluster_id").is(clusterId)
                : new Criteria().orOperator(
                        Criteria.where("cluster_id").is(clusterId),
                        Criteria.where("article_id").in(articleIds)
                );
        UpdateResult rawArticlesResult = mongoTemplate.updateMulti(
                Query.query(rawArticleCriteria),
                new Update()
                        .set("safety_status", blockedStatus)
                        .set("safety_reason", reason),
                "raw_articles"
        );
        long articlesBlocked = rawArticlesResult != null
                ? Math.max(rawArticlesResult.getMatchedCount(), rawArticlesResult.getModifiedCount())
                : 0L;

        bumpPlazaCacheVersions(channelKey);

        boolean qdrantSyncQueued = false;
        String commandId = null;
        if (opsCommandPublisher != null) {
            try {
                PublishedOpsCommand cmd = opsCommandPublisher.publishContentBlockSync(
                        clusterId,
                        reason,
                        actor != null && actor.user() != null ? actor.user().userId() : null,
                        actor != null ? actor.traceId() : null
                );
                qdrantSyncQueued = true;
                commandId = cmd.commandId();
            } catch (Exception ex) {
                log.warn("Failed to enqueue content.block_sync for cluster_id={}: {}", clusterId, ex.getMessage());
            }
        }

        if (auditLogService != null && actor != null) {
            String auditReason = note != null ? reason + ": " + note : reason;
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("cluster_safety_status", prevClusterSafety);
            before.put("event_safety_status", prevEventSafety);

            Map<String, Object> after = new LinkedHashMap<>();
            after.put("safety_status", blockedStatus);
            after.put("safety_reason", reason);
            after.put("articles_blocked", articlesBlocked);
            after.put("qdrant_sync_queued", qdrantSyncQueued);
            after.put("already_blocked", alreadyBlocked);

            auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                    actor.user(),
                    actor.ip(),
                    "event.block",
                    "event",
                    resolvedEventId,
                    auditReason,
                    before,
                    after
            ));
        }

        return new AdminEventBlockPayload(
                resolvedEventId,
                clusterId,
                blockedStatus,
                reason,
                articlesBlocked,
                qdrantSyncQueued,
                commandId,
                alreadyBlocked
        );
    }

    public AdminUserPageResponse listUsers(AdminUserQuery query) {
        int page = query != null ? Math.max(1, query.page()) : 1;
        int pageSize = query != null ? Math.max(1, Math.min(MAX_PAGE_SIZE, query.pageSize())) : 20;

        List<Criteria> filters = new ArrayList<>();
        if (query != null) {
            if (query.q() != null && !query.q().isBlank()) {
                String pattern = Pattern.quote(query.q().trim());
                filters.add(new Criteria().orOperator(
                        Criteria.where("email").regex(pattern, "i"),
                        Criteria.where("display_name").regex(pattern, "i")
                ));
            }
            if (query.status() != null && !query.status().isBlank()) {
                filters.add(Criteria.where("status").is(validateEnum(query.status(), VALID_USER_STATUSES, "status")));
            }
            if (query.role() != null && !query.role().isBlank()) {
                filters.add(Criteria.where("role").is(validateEnum(query.role(), VALID_USER_ROLES, "role")));
            }
            if (query.planTier() != null && !query.planTier().isBlank()) {
                filters.add(Criteria.where("plan_tier").is(validateEnum(query.planTier(), VALID_PLAN_TIERS, "plan_tier")));
            }
        }

        Query countQuery = new Query();
        Query pageQuery = new Query();
        if (!filters.isEmpty()) {
            Criteria combined = filters.size() == 1
                    ? filters.get(0)
                    : new Criteria().andOperator(filters.toArray(new Criteria[0]));
            countQuery.addCriteria(combined);
            pageQuery.addCriteria(combined);
        }

        long total = mongoTemplate.count(countQuery, UserDocument.class, "users");
        pageQuery.with(Sort.by(Sort.Direction.DESC, "created_at"))
                .skip((long) (page - 1) * pageSize)
                .limit(pageSize);

        List<UserDocument> users = mongoTemplate.find(pageQuery, UserDocument.class, "users");
        List<AdminUserItem> items = (users == null || users.isEmpty())
                ? List.of()
                : users.stream().map(this::toAdminUserItem).toList();
        return new AdminUserPageResponse(page, pageSize, total, items);
    }

    public AdminUserItem updateUser(String userId, AdminUserPatchRequest request, AdminActor actor) {
        String normalizedUserId = requireNonBlank(userId, "user_id");
        if (request == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "request body is required");
        }

        String nextStatus = normalizeOptionalEnum(request.status(), VALID_USER_STATUSES, "status");
        String nextRole = normalizeOptionalEnum(request.role(), VALID_USER_ROLES, "role");
        String nextPlanTier = normalizeOptionalEnum(request.planTier(), VALID_PLAN_TIERS, "plan_tier");
        if (nextStatus == null && nextRole == null && nextPlanTier == null) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "at least one of status, role, or plan_tier must be provided"
            );
        }
        String reason = normalizeOptionalText(request.reason(), "reason");

        UserDocument existing = userRepository.findByUserId(normalizedUserId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "user not found"));

        String targetStatus = nextStatus != null ? nextStatus : existing.status();
        String targetRole = nextRole != null ? nextRole : existing.role();
        String targetPlanTier = nextPlanTier != null ? nextPlanTier : existing.planTier();

        boolean isSelf = actor != null && actor.user() != null
                && existing.userId().equals(actor.user().userId());
        if (isSelf && "disabled".equals(targetStatus)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "cannot disable your own admin account");
        }
        if (isSelf && !"admin".equals(targetRole)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "cannot demote your own admin role");
        }

        boolean wasActiveAdmin = "admin".equals(existing.role()) && "active".equals(existing.status());
        boolean willRemainActiveAdmin = "admin".equals(targetRole) && "active".equals(targetStatus);
        if (wasActiveAdmin && !willRemainActiveAdmin) {
            long activeAdminCount = userRepository.countByRoleAndStatus("admin", "active");
            if (activeAdminCount <= 1L) {
                throw new PulseHubException(
                        ErrorCode.BAD_REQUEST,
                        "cannot disable or demote the last active admin"
                );
            }
        }

        boolean statusChangedToDisabled = !"disabled".equals(existing.status()) && "disabled".equals(targetStatus);
        boolean roleChanged = !targetRole.equals(existing.role());
        boolean planTierChanged = !targetPlanTier.equalsIgnoreCase(existing.planTier());
        boolean shouldBumpTokenVersion = statusChangedToDisabled || roleChanged;
        long nextTokenVersion = shouldBumpTokenVersion
                ? existing.effectiveTokenVersion() + 1L
                : existing.effectiveTokenVersion();

        Instant now = Instant.now();
        // Admin manual grant to pro -> permanent (plan_expires_at = null); downgrade to beta_free -> null.
        Instant targetPlanExpiresAt = planTierChanged ? null : existing.planExpiresAt();

        UserDocument updated = existing.withGovernanceUpdate(
                targetRole, targetPlanTier, targetPlanExpiresAt, targetStatus, nextTokenVersion, now);
        UserDocument saved = userRepository.save(updated);

        if (planTierChanged) {
            if (effectivePlanService != null) {
                effectivePlanService.evict(saved.userId());
            }
            if (planOrderRepository != null) {
                planOrderRepository.save(new PlanOrderDocument(
                        null,
                        "ord_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                        saved.userId(),
                        saved.email(),
                        saved.workspaceId() != null ? saved.workspaceId() : saved.userId(),
                        PlanOrderDocument.SOURCE_ADMIN_GRANT,
                        null,
                        null,
                        null,
                        existing.planTier(),
                        saved.planTier(),
                        0,
                        now,
                        null,
                        0.0,
                        PlanOrderDocument.STATUS_COMPLETED,
                        now,
                        PlanOrderDocument.CURRENT_SCHEMA_VERSION
                ));
            }
        }

        if (shouldBumpTokenVersion && authSessionService != null) {
            authSessionService.cacheTokenVersion(saved.userId(), nextTokenVersion);
        }

        if (auditLogService != null && actor != null) {
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", existing.status());
            before.put("role", existing.role());
            before.put("plan_tier", existing.planTier());
            before.put("token_version", existing.effectiveTokenVersion());

            Map<String, Object> after = new LinkedHashMap<>();
            after.put("status", saved.status());
            after.put("role", saved.role());
            after.put("plan_tier", saved.planTier());
            after.put("token_version", saved.effectiveTokenVersion());

            auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                    actor.user(),
                    actor.ip(),
                    "user.update",
                    "user",
                    saved.userId(),
                    reason,
                    before,
                    after
            ));
        }

        return toAdminUserItem(saved);
    }

    public AdminUserRevokeSessionsPayload revokeUserSessions(
            String userId,
            AdminUserRevokeSessionsRequest request,
            AdminActor actor
    ) {
        String normalizedUserId = requireNonBlank(userId, "user_id");
        String reason = normalizeOptionalText(request != null ? request.reason() : null, "reason");

        UserDocument existing = userRepository.findByUserId(normalizedUserId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "user not found"));

        long previousVersion = existing.effectiveTokenVersion();
        long nextVersion = previousVersion + 1L;
        UserDocument updated = existing.withTokenVersion(nextVersion, Instant.now());
        UserDocument saved = userRepository.save(updated);
        if (authSessionService != null) {
            authSessionService.cacheTokenVersion(saved.userId(), nextVersion);
        }

        if (auditLogService != null && actor != null) {
            auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                    actor.user(),
                    actor.ip(),
                    "user.revoke_sessions",
                    "user",
                    saved.userId(),
                    reason,
                    Map.of("token_version", previousVersion),
                    Map.of("token_version", nextVersion, "revoked", true)
            ));
        }

        return new AdminUserRevokeSessionsPayload(saved.userId(), nextVersion, true);
    }

    private AdminUserItem toAdminUserItem(UserDocument user) {
        long radarCount = radarRuleRepository != null ? radarRuleRepository.countByUserId(user.userId()) : 0L;
        return new AdminUserItem(
                user.userId(),
                user.email(),
                user.displayName(),
                user.role(),
                user.planTier(),
                user.status(),
                user.effectiveEmailVerified(),
                user.effectiveTokenVersion(),
                radarCount,
                user.createdAt(),
                user.updatedAt()
        );
    }

    private void bumpPlazaCacheVersions(String channelKey) {
        EventCacheVersionService.bumpPlazaSafe(redisTemplate, channelKey);
    }

    private static String resolveBlockReason(String rawReason) {
        if (rawReason == null || rawReason.isBlank()) {
            return "manual_block";
        }
        return validateEnum(rawReason, VALID_BLOCK_REASONS, "reason");
    }

    private static String normalizeOptionalEnum(String raw, Set<String> allowed, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return validateEnum(raw, allowed, field);
    }

    private static String validateEnum(String raw, Set<String> allowed, String field) {
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid " + field + ": " + raw);
        }
        return normalized;
    }

    private static String normalizeOptionalText(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > MAX_NOTE_LENGTH) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, field + " must be at most " + MAX_NOTE_LENGTH + " characters");
        }
        return trimmed;
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, field + " is required");
        }
        return value.trim();
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate.trim();
            }
        }
        return null;
    }

    private static String asString(Object value) {
        return com.pulsehub.api.common.BsonDocumentUtils.asString(value);
    }

    private static List<String> extractStringList(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            if (item != null) {
                String value = item.toString().trim();
                if (!value.isEmpty()) {
                    result.add(value);
                }
            }
        }
        return result;
    }

    public record AdminActor(
            AuthenticatedUser user,
            String ip,
            String traceId
    ) {
    }

    public record AdminUserQuery(
            String q,
            String status,
            String role,
            String planTier,
            int page,
            int pageSize
    ) {
    }
}
