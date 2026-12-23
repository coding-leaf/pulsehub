package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AdminPlanOrderPageResponse;
import com.pulsehub.api.api.dto.AdminPlanOrderPageResponse.AdminPlanOrderSummary;
import com.pulsehub.api.api.dto.AdminRedemptionCodeItem;
import com.pulsehub.api.api.dto.AdminRedemptionPageResponse;
import com.pulsehub.api.api.dto.AdminRedemptionPageResponse.AdminRedemptionSummary;
import com.pulsehub.api.api.dto.BillingPlanItemDto;
import com.pulsehub.api.api.dto.BillingPlansResponse;
import com.pulsehub.api.api.dto.CreateRedemptionBatchRequest;
import com.pulsehub.api.api.dto.CurrentPlanInfoDto;
import com.pulsehub.api.api.dto.GeneratedRedemptionCodeItemDto;
import com.pulsehub.api.api.dto.PlanOrderItemDto;
import com.pulsehub.api.api.dto.RedeemPlanCodeResponse;
import com.pulsehub.api.api.dto.RedemptionBatchResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.PlanOrderDocument;
import com.pulsehub.api.domain.RedemptionCodeDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.PlanOrderRepository;
import com.pulsehub.api.repository.RedemptionCodeRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.service.EffectivePlanService.EffectivePlan;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Handles B2B seat redemption code issuance, atomic single-document redemption,
 * plan entitlement comparison, order ledgers, and admin revocation/audit logging.
 * Plaintext redemption codes are NEVER persisted in MongoDB or admin audit logs.
 */
@Service
public class BillingRedemptionService {

    private static final String CODE_CHARSET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String CODE_PREFIX = "PH-PRO-";
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_BATCH_SIZE = 50;
    private static final int MAX_DURATION_DAYS = 3650;
    private static final int MAX_SEAT_NOTE_LEN = 120;
    private static final int MAX_REVOKE_REASON_LEN = 200;
    private static final Set<String> VALID_REDEMPTION_STATUSES = Set.of(
            RedemptionCodeDocument.STATUS_ACTIVE,
            RedemptionCodeDocument.STATUS_REDEEMED,
            RedemptionCodeDocument.STATUS_REVOKED,
            RedemptionCodeDocument.STATUS_EXPIRED
    );
    private static final Set<String> VALID_ORDER_SOURCES = Set.of(
            PlanOrderDocument.SOURCE_REDEMPTION_CODE,
            PlanOrderDocument.SOURCE_ADMIN_GRANT
    );

    private final MongoTemplate mongoTemplate;
    private final UserRepository userRepository;
    private final RedemptionCodeRepository redemptionCodeRepository;
    private final PlanOrderRepository planOrderRepository;
    private final EffectivePlanService effectivePlanService;
    private final JwtTokenProvider jwtTokenProvider;
    private final SlidingWindowRateLimiter rateLimiter;
    private final PulseHubProperties properties;
    private final AdminAuditLogService auditLogService;
    private final SecureRandom secureRandom = new SecureRandom();

    public BillingRedemptionService(
            MongoTemplate mongoTemplate,
            UserRepository userRepository,
            RedemptionCodeRepository redemptionCodeRepository,
            PlanOrderRepository planOrderRepository,
            EffectivePlanService effectivePlanService,
            JwtTokenProvider jwtTokenProvider,
            SlidingWindowRateLimiter rateLimiter,
            PulseHubProperties properties,
            AdminAuditLogService auditLogService
    ) {
        this.mongoTemplate = mongoTemplate;
        this.userRepository = userRepository;
        this.redemptionCodeRepository = redemptionCodeRepository;
        this.planOrderRepository = planOrderRepository;
        this.effectivePlanService = effectivePlanService;
        this.jwtTokenProvider = jwtTokenProvider;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.auditLogService = auditLogService;
    }

    public BillingPlansResponse getBillingPlans(AuthenticatedUser principal) {
        UserDocument user = userRepository.findByUserId(principal.userId())
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "account unavailable"));

        EffectivePlan effectivePlan = effectivePlanService.resolveFromUser(user);
        CurrentPlanInfoDto currentPlan = new CurrentPlanInfoDto(
                effectivePlan.planTier(),
                effectivePlan.planExpiresAt(),
                effectivePlan.isPermanent()
        );

        List<BillingPlanItemDto> plans = List.of(
                toPlanItem(EffectivePlanService.PLAN_FREE, "公测免费版", 0.0, properties.quotas().betaFree()),
                toPlanItem(EffectivePlanService.PLAN_PRO, "专业版 Pro", 29.0, properties.quotas().pro())
        );

        List<PlanOrderItemDto> orders = planOrderRepository.findTop50ByUserIdOrderByCreatedAtDesc(user.userId())
                .stream()
                .map(BillingRedemptionService::toOrderItem)
                .toList();

        return new BillingPlansResponse(currentPlan, plans, orders);
    }

    public RedeemPlanCodeResponse redeem(AuthenticatedUser principal, String rawCode) {
        rateLimiter.checkAllowed(RateLimitPolicies.BILLING_REDEEM, principal.userId());

        String normalizedCode = normalizeCodeInput(rawCode);
        if (normalizedCode.isEmpty() || normalizedCode.length() < 4 || normalizedCode.length() > 64) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "兑换码格式无效，请检查后重试");
        }
        String codeHash = sha256Hex(normalizedCode);

        UserDocument user = userRepository.findByUserId(principal.userId())
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "account unavailable"));

        Instant now = Instant.now();
        EffectivePlan currentPlan = effectivePlanService.resolveFromUser(user, now);

        // Permanent Pro must be rejected BEFORE consuming the redemption code.
        if (EffectivePlanService.PLAN_PRO.equals(currentPlan.planTier()) && currentPlan.isPermanent()) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "当前账号已为永久专业版，无需重复核销兑换码"
            );
        }

        // Single-document atomic claim prevents concurrent double-spend.
        Query claimQuery = Query.query(new Criteria().andOperator(
                Criteria.where("code_hash").is(codeHash),
                Criteria.where("status").is(RedemptionCodeDocument.STATUS_ACTIVE),
                new Criteria().orOperator(
                        Criteria.where("expires_at").is(null),
                        Criteria.where("expires_at").gt(Date.from(now))
                )
        ));
        Update claimUpdate = new Update()
                .set("status", RedemptionCodeDocument.STATUS_REDEEMED)
                .set("redeemed_by_user_id", user.userId())
                .set("redeemed_by_email", user.email())
                .set("redeemed_at", Date.from(now));

        RedemptionCodeDocument claimed = mongoTemplate.findAndModify(
                claimQuery,
                claimUpdate,
                FindAndModifyOptions.options().returnNew(true),
                RedemptionCodeDocument.class
        );
        if (claimed == null) {
            throw mapUnclaimableCodeError(codeHash, now);
        }

        int durationDays = Math.max(1, claimed.durationDays());
        Instant effectiveFrom = (EffectivePlanService.PLAN_PRO.equals(currentPlan.planTier())
                && currentPlan.planExpiresAt() != null
                && currentPlan.planExpiresAt().isAfter(now))
                ? currentPlan.planExpiresAt()
                : now;
        Instant effectiveUntil = effectiveFrom.plus(Duration.ofDays(durationDays));

        UserDocument updatedUser = user.withPlan(EffectivePlanService.PLAN_PRO, effectiveUntil, now);
        userRepository.save(updatedUser);

        PlanOrderDocument order = new PlanOrderDocument(
                null,
                "ord_" + randomHex(12),
                user.userId(),
                user.email(),
                user.workspaceId() != null ? user.workspaceId() : user.userId(),
                PlanOrderDocument.SOURCE_REDEMPTION_CODE,
                claimed.codeId(),
                claimed.batchId(),
                claimed.codeMasked(),
                currentPlan.planTier(),
                EffectivePlanService.PLAN_PRO,
                durationDays,
                effectiveFrom,
                effectiveUntil,
                calculateReferencePriceCny(durationDays),
                PlanOrderDocument.STATUS_COMPLETED,
                now,
                PlanOrderDocument.CURRENT_SCHEMA_VERSION
        );
        PlanOrderDocument savedOrder = planOrderRepository.save(order);

        effectivePlanService.evict(user.userId());

        AuthenticatedUser refreshedPrincipal = new AuthenticatedUser(
                updatedUser.userId(),
                updatedUser.email(),
                updatedUser.role(),
                EffectivePlanService.PLAN_PRO,
                updatedUser.effectiveTokenVersion()
        );
        String refreshedToken = jwtTokenProvider.issueToken(refreshedPrincipal);

        return new RedeemPlanCodeResponse(
                EffectivePlanService.PLAN_PRO,
                effectiveUntil,
                refreshedToken,
                toOrderItem(savedOrder)
        );
    }

    public RedemptionBatchResponse createBatch(
            CreateRedemptionBatchRequest request,
            AdminGovernanceService.AdminActor actor
    ) {
        if (request == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "request body is required");
        }
        int count = request.count();
        if (count < 1 || count > MAX_BATCH_SIZE) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "count must be between 1 and " + MAX_BATCH_SIZE);
        }
        int durationDays = request.durationDays();
        if (durationDays < 1 || durationDays > MAX_DURATION_DAYS) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "duration_days must be between 1 and " + MAX_DURATION_DAYS);
        }
        String targetPlanTier = (request.targetPlanTier() == null || request.targetPlanTier().isBlank())
                ? EffectivePlanService.PLAN_PRO
                : request.targetPlanTier().trim().toLowerCase(Locale.ROOT);
        if (!EffectivePlanService.PLAN_PRO.equals(targetPlanTier)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "target_plan_tier currently only supports pro");
        }
        Integer expiresInDays = request.expiresInDays();
        if (expiresInDays != null && (expiresInDays < 1 || expiresInDays > MAX_DURATION_DAYS)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "expires_in_days must be between 1 and " + MAX_DURATION_DAYS);
        }
        String seatNote = normalizeOptionalText(request.seatNote(), MAX_SEAT_NOTE_LEN, "seat_note");

        Instant now = Instant.now();
        Instant expiresAt = expiresInDays != null ? now.plus(Duration.ofDays(expiresInDays)) : null;
        String batchId = "bat_" + randomHex(12);
        String createdBy = (actor != null && actor.user() != null && actor.user().email() != null)
                ? actor.user().email()
                : "admin";
        double referencePriceEach = calculateReferencePriceCny(durationDays);

        List<GeneratedRedemptionCodeItemDto> responseCodes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String codeId = "rcd_" + randomHex(12);
            String rawCode = generateRedemptionCode();
            String codeMasked = maskCode(rawCode);
            String codeHash = sha256Hex(normalizeCodeInput(rawCode));

            RedemptionCodeDocument doc = new RedemptionCodeDocument(
                    null,
                    codeId,
                    batchId,
                    codeHash,
                    codeMasked,
                    targetPlanTier,
                    durationDays,
                    seatNote,
                    RedemptionCodeDocument.STATUS_ACTIVE,
                    expiresAt,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    createdBy,
                    now,
                    RedemptionCodeDocument.CURRENT_SCHEMA_VERSION
            );
            redemptionCodeRepository.save(doc);
            responseCodes.add(new GeneratedRedemptionCodeItemDto(codeId, rawCode, codeMasked));
        }

        if (auditLogService != null && actor != null) {
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("batch_id", batchId);
            after.put("target_plan_tier", targetPlanTier);
            after.put("duration_days", durationDays);
            after.put("count", count);
            after.put("expires_at", expiresAt != null ? expiresAt.toString() : null);
            after.put("seat_note", seatNote);
            after.put("reference_price_cny_each", referencePriceEach);
            auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                    actor.user(),
                    actor.ip(),
                    "redemption.batch_create",
                    "redemption_batch",
                    batchId,
                    seatNote,
                    null,
                    after
            ));
        }

        return new RedemptionBatchResponse(
                batchId,
                targetPlanTier,
                durationDays,
                count,
                expiresAt,
                seatNote,
                referencePriceEach,
                now,
                responseCodes
        );
    }

    public AdminRedemptionPageResponse listAdminRedemptions(AdminRedemptionQuery query) {
        int page = query != null ? Math.max(1, query.page()) : 1;
        int size = query != null ? Math.max(1, Math.min(MAX_PAGE_SIZE, query.size())) : 20;
        Instant now = Instant.now();

        List<Criteria> filters = new ArrayList<>();
        if (query != null) {
            if (query.status() != null && !query.status().isBlank()) {
                String status = query.status().trim().toLowerCase(Locale.ROOT);
                if (!VALID_REDEMPTION_STATUSES.contains(status)) {
                    throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid status: " + query.status());
                }
                filters.add(buildStatusCriteria(status, now));
            }
            if (query.batchId() != null && !query.batchId().isBlank()) {
                filters.add(Criteria.where("batch_id").is(query.batchId().trim()));
            }
            if (query.q() != null && !query.q().isBlank()) {
                String pattern = Pattern.quote(query.q().trim());
                filters.add(new Criteria().orOperator(
                        Criteria.where("code_id").regex(pattern, "i"),
                        Criteria.where("batch_id").regex(pattern, "i"),
                        Criteria.where("code_masked").regex(pattern, "i"),
                        Criteria.where("seat_note").regex(pattern, "i"),
                        Criteria.where("redeemed_by_email").regex(pattern, "i")
                ));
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

        long total = mongoTemplate.count(countQuery, RedemptionCodeDocument.COLLECTION);
        pageQuery.with(Sort.by(Sort.Direction.DESC, "created_at"))
                .skip((long) (page - 1) * size)
                .limit(size);

        List<RedemptionCodeDocument> docs = mongoTemplate.find(
                pageQuery, RedemptionCodeDocument.class, RedemptionCodeDocument.COLLECTION);
        List<AdminRedemptionCodeItem> items = (docs == null || docs.isEmpty())
                ? List.of()
                : docs.stream().map(doc -> toAdminCodeItem(doc, now)).toList();

        AdminRedemptionSummary summary = new AdminRedemptionSummary(
                mongoTemplate.count(Query.query(buildStatusCriteria(RedemptionCodeDocument.STATUS_ACTIVE, now)),
                        RedemptionCodeDocument.COLLECTION),
                mongoTemplate.count(Query.query(buildStatusCriteria(RedemptionCodeDocument.STATUS_REDEEMED, now)),
                        RedemptionCodeDocument.COLLECTION),
                mongoTemplate.count(Query.query(buildStatusCriteria(RedemptionCodeDocument.STATUS_REVOKED, now)),
                        RedemptionCodeDocument.COLLECTION),
                mongoTemplate.count(Query.query(buildStatusCriteria(RedemptionCodeDocument.STATUS_EXPIRED, now)),
                        RedemptionCodeDocument.COLLECTION)
        );

        return new AdminRedemptionPageResponse(items, page, size, total, summary);
    }

    public AdminRedemptionCodeItem revokeCode(
            String codeId,
            String rawReason,
            AdminGovernanceService.AdminActor actor
    ) {
        if (codeId == null || codeId.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "code_id is required");
        }
        String normalizedCodeId = codeId.trim();
        String reason = normalizeOptionalText(rawReason, MAX_REVOKE_REASON_LEN, "reason");
        Instant now = Instant.now();
        String revokedBy = (actor != null && actor.user() != null && actor.user().email() != null)
                ? actor.user().email()
                : "admin";

        Query revokeQuery = Query.query(Criteria.where("code_id").is(normalizedCodeId)
                .and("status").is(RedemptionCodeDocument.STATUS_ACTIVE));
        Update revokeUpdate = new Update()
                .set("status", RedemptionCodeDocument.STATUS_REVOKED)
                .set("revoked_by", revokedBy)
                .set("revoked_at", Date.from(now))
                .set("revoke_reason", reason);

        RedemptionCodeDocument revoked = mongoTemplate.findAndModify(
                revokeQuery,
                revokeUpdate,
                FindAndModifyOptions.options().returnNew(true),
                RedemptionCodeDocument.class
        );
        if (revoked == null) {
            RedemptionCodeDocument existing = redemptionCodeRepository.findByCodeId(normalizedCodeId)
                    .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "兑换码不存在"));
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "仅可作废未核销的兑换码（当前状态：" + existing.effectiveStatus(now) + "）"
            );
        }

        if (auditLogService != null && actor != null) {
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("status", RedemptionCodeDocument.STATUS_ACTIVE);
            before.put("code_masked", revoked.codeMasked());
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("status", RedemptionCodeDocument.STATUS_REVOKED);
            after.put("code_masked", revoked.codeMasked());
            after.put("batch_id", revoked.batchId());
            auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                    actor.user(),
                    actor.ip(),
                    "redemption.revoke",
                    "redemption_code",
                    revoked.codeId(),
                    reason,
                    before,
                    after
            ));
        }

        return toAdminCodeItem(revoked, now);
    }

    public AdminPlanOrderPageResponse listAdminPlanOrders(AdminPlanOrderQuery query) {
        int page = query != null ? Math.max(1, query.page()) : 1;
        int size = query != null ? Math.max(1, Math.min(MAX_PAGE_SIZE, query.size())) : 20;
        Instant now = Instant.now();

        List<Criteria> filters = new ArrayList<>();
        if (query != null) {
            if (query.source() != null && !query.source().isBlank()) {
                String source = query.source().trim().toLowerCase(Locale.ROOT);
                if (!VALID_ORDER_SOURCES.contains(source)) {
                    throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid source: " + query.source());
                }
                filters.add(Criteria.where("source").is(source));
            }
            if (query.q() != null && !query.q().isBlank()) {
                String pattern = Pattern.quote(query.q().trim());
                filters.add(new Criteria().orOperator(
                        Criteria.where("order_id").regex(pattern, "i"),
                        Criteria.where("user_email").regex(pattern, "i"),
                        Criteria.where("user_id").regex(pattern, "i"),
                        Criteria.where("code_masked").regex(pattern, "i"),
                        Criteria.where("batch_id").regex(pattern, "i")
                ));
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

        long total = mongoTemplate.count(countQuery, PlanOrderDocument.COLLECTION);
        pageQuery.with(Sort.by(Sort.Direction.DESC, "created_at"))
                .skip((long) (page - 1) * size)
                .limit(size);

        List<PlanOrderDocument> docs = mongoTemplate.find(
                pageQuery, PlanOrderDocument.class, PlanOrderDocument.COLLECTION);
        List<PlanOrderItemDto> items = (docs == null || docs.isEmpty())
                ? List.of()
                : docs.stream().map(BillingRedemptionService::toOrderItem).toList();

        long totalOrders = mongoTemplate.count(new Query(), PlanOrderDocument.COLLECTION);
        long redemptionOrders = mongoTemplate.count(
                Query.query(Criteria.where("source").is(PlanOrderDocument.SOURCE_REDEMPTION_CODE)),
                PlanOrderDocument.COLLECTION);
        long adminGrantOrders = mongoTemplate.count(
                Query.query(Criteria.where("source").is(PlanOrderDocument.SOURCE_ADMIN_GRANT)),
                PlanOrderDocument.COLLECTION);

        // Partial projection MUST map to org.bson.Document (database-guidelines §1.4).
        Query revenueQuery = Query.query(Criteria.where("source").is(PlanOrderDocument.SOURCE_REDEMPTION_CODE));
        revenueQuery.fields().include("reference_price_cny");
        List<Document> revenueDocs = mongoTemplate.find(revenueQuery, Document.class, PlanOrderDocument.COLLECTION);
        BigDecimal totalRevenue = BigDecimal.ZERO;
        if (revenueDocs != null) {
            for (Document doc : revenueDocs) {
                Object val = doc.get("reference_price_cny");
                if (val instanceof Number number) {
                    totalRevenue = totalRevenue.add(BigDecimal.valueOf(number.doubleValue()));
                }
            }
        }
        double roundedRevenue = totalRevenue.setScale(2, RoundingMode.HALF_UP).doubleValue();

        long activeProUsers = mongoTemplate.count(Query.query(new Criteria().andOperator(
                Criteria.where("status").is("active"),
                Criteria.where("plan_tier").is(EffectivePlanService.PLAN_PRO),
                new Criteria().orOperator(
                        Criteria.where("plan_expires_at").is(null),
                        Criteria.where("plan_expires_at").gt(Date.from(now))
                )
        )), "users");

        AdminPlanOrderSummary summary = new AdminPlanOrderSummary(
                totalOrders,
                redemptionOrders,
                adminGrantOrders,
                roundedRevenue,
                activeProUsers
        );

        return new AdminPlanOrderPageResponse(items, page, size, total, summary);
    }

    private PulseHubException mapUnclaimableCodeError(String codeHash, Instant now) {
        RedemptionCodeDocument existing = redemptionCodeRepository.findByCodeHash(codeHash).orElse(null);
        if (existing == null) {
            return new PulseHubException(ErrorCode.BAD_REQUEST, "兑换码无效或不存在");
        }
        String effectiveStatus = existing.effectiveStatus(now);
        return switch (effectiveStatus) {
            case RedemptionCodeDocument.STATUS_REDEEMED ->
                    new PulseHubException(ErrorCode.BAD_REQUEST, "该兑换码已被使用");
            case RedemptionCodeDocument.STATUS_REVOKED ->
                    new PulseHubException(ErrorCode.BAD_REQUEST, "该兑换码已作废");
            case RedemptionCodeDocument.STATUS_EXPIRED ->
                    new PulseHubException(ErrorCode.BAD_REQUEST, "该兑换码已过期");
            default -> new PulseHubException(ErrorCode.BAD_REQUEST, "兑换码当前不可核销");
        };
    }

    private static Criteria buildStatusCriteria(String status, Instant now) {
        return switch (status) {
            case RedemptionCodeDocument.STATUS_ACTIVE -> new Criteria().andOperator(
                    Criteria.where("status").is(RedemptionCodeDocument.STATUS_ACTIVE),
                    new Criteria().orOperator(
                            Criteria.where("expires_at").is(null),
                            Criteria.where("expires_at").gt(Date.from(now))
                    )
            );
            case RedemptionCodeDocument.STATUS_EXPIRED -> new Criteria().orOperator(
                    Criteria.where("status").is(RedemptionCodeDocument.STATUS_EXPIRED),
                    new Criteria().andOperator(
                            Criteria.where("status").is(RedemptionCodeDocument.STATUS_ACTIVE),
                            Criteria.where("expires_at").lte(Date.from(now))
                    )
            );
            default -> Criteria.where("status").is(status);
        };
    }

    public static double calculateReferencePriceCny(int durationDays) {
        if (durationDays == 30) {
            return 29.0;
        }
        if (durationDays == 90) {
            return 79.0;
        }
        if (durationDays == 365) {
            return 269.0;
        }
        return BigDecimal.valueOf(durationDays)
                .multiply(BigDecimal.valueOf(29.0))
                .divide(BigDecimal.valueOf(30.0), 2, RoundingMode.HALF_UP)
                .doubleValue();
    }

    public static String normalizeCodeInput(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim()
                .toUpperCase(Locale.ROOT)
                .replaceAll("[\\s-]+", "");
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static String maskCode(String formattedCode) {
        String normalized = normalizeCodeInput(formattedCode);
        String tail = normalized.length() >= 4
                ? normalized.substring(normalized.length() - 4)
                : normalized;
        return CODE_PREFIX + "****-" + tail;
    }

    private String generateRedemptionCode() {
        StringBuilder body = new StringBuilder(12);
        for (int i = 0; i < 12; i++) {
            body.append(CODE_CHARSET.charAt(secureRandom.nextInt(CODE_CHARSET.length())));
        }
        return CODE_PREFIX + body.substring(0, 4) + "-" + body.substring(4, 8) + "-" + body.substring(8, 12);
    }

    private static String randomHex(int length) {
        return UUID.randomUUID().toString().replace("-", "").substring(0, length);
    }

    private static String normalizeOptionalText(String raw, int maxLen, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > maxLen) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, field + " must be at most " + maxLen + " characters");
        }
        return trimmed;
    }

    private static BillingPlanItemDto toPlanItem(
            String planTier,
            String displayName,
            double monthlyPriceCny,
            PulseHubProperties.TierQuota quota
    ) {
        return new BillingPlanItemDto(
                planTier,
                displayName,
                monthlyPriceCny,
                quota.radarLimit(),
                quota.radarMatches(),
                quota.webhookPushes(),
                quota.exports(),
                quota.apiRequests(),
                quota.aiQaPerDay(),
                quota.radarDigestsPerDay()
        );
    }

    public static PlanOrderItemDto toOrderItem(PlanOrderDocument doc) {
        return new PlanOrderItemDto(
                doc.orderId(),
                doc.userId(),
                doc.userEmail(),
                doc.source(),
                doc.codeId(),
                doc.batchId(),
                doc.codeMasked(),
                doc.fromPlanTier(),
                doc.toPlanTier(),
                doc.durationDays(),
                doc.effectiveFrom(),
                doc.effectiveUntil(),
                doc.referencePriceCny(),
                doc.status(),
                doc.createdAt()
        );
    }

    private static AdminRedemptionCodeItem toAdminCodeItem(RedemptionCodeDocument doc, Instant now) {
        return new AdminRedemptionCodeItem(
                doc.codeId(),
                doc.batchId(),
                doc.codeMasked(),
                doc.targetPlanTier(),
                doc.durationDays(),
                doc.seatNote(),
                doc.effectiveStatus(now),
                doc.expiresAt(),
                doc.redeemedByUserId(),
                doc.redeemedByEmail(),
                doc.redeemedAt(),
                doc.revokedBy(),
                doc.revokedAt(),
                doc.revokeReason(),
                doc.createdBy(),
                doc.createdAt()
        );
    }

    public record AdminRedemptionQuery(
            String status,
            String batchId,
            String q,
            int page,
            int size
    ) {
    }

    public record AdminPlanOrderQuery(
            String source,
            String q,
            int page,
            int size
    ) {
    }
}
