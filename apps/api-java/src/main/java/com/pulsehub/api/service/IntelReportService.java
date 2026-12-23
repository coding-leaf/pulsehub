package com.pulsehub.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.IntelReportDtos.CreateReportShareRequest;
import com.pulsehub.api.api.dto.IntelReportDtos.CreateReportShareResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.DeleteReportResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.GenerateReportRequest;
import com.pulsehub.api.api.dto.IntelReportDtos.PublicShareResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.PublicSharedReportDto;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportBulletPointDto;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportCitationDto;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportDetailResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportListResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportSectionDto;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportShareItem;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportShareListResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportSummaryItem;
import com.pulsehub.api.api.dto.IntelReportDtos.UpdateReportRequest;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.EditorialTextUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.IntelReportDocument;
import com.pulsehub.api.domain.IntelReportDocument.ReportBulletPoint;
import com.pulsehub.api.domain.IntelReportDocument.ReportCitation;
import com.pulsehub.api.domain.IntelReportDocument.ReportSection;
import com.pulsehub.api.domain.QuotaUsageDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.ReportShareDocument;
import com.pulsehub.api.domain.ReportTemplateDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.RedisStreamPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.IntelReportRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.ReportShareRepository;
import com.pulsehub.api.repository.ReportTemplateRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Manages AI intelligence report generation, real token/cost persistence,
 * dynamic Fail-Closed sanitization on every read, Markdown export, and public share links.
 */
@Service
public class IntelReportService {

    public static final Set<String> VALID_TEMPLATES = Set.of(
            "weekly_brief",
            "competitor_watch",
            "event_retrospective",
            "policy_compliance",
            "custom"
    );
    public static final String TEMPLATE_CUSTOM = "custom";
    public static final Set<String> VALID_SOURCE_MODES = Set.of("events", "radar");
    public static final String DEFAULT_LENGTH_TIER = IntelReportDocument.DEFAULT_LENGTH_TIER;
    public static final Set<String> VALID_WRITING_STYLES = Set.of(
            "executive",
            "analyst",
            "newsletter",
            "plain"
    );
    public static final Set<String> VALID_LENGTH_TIERS = Set.of(
            "concise",
            "standard",
            "deep"
    );
    public static final String REDACTED_PLACEHOLDER = "该关联事件已下线，相关内容已依规遮蔽";
    public static final String REDACTED_SECTION_CONTENT = "该段落涉及已下线或受限内容，已依规遮蔽";
    public static final String REDACTED_SUMMARY_FALLBACK = "部分关联事件已下线，相关摘要已依规遮蔽";
    public static final int MAX_REPORT_EVENTS = 12;
    public static final int MAX_FOCUS_NOTE_LENGTH = 400;
    public static final int MAX_CUSTOM_STYLE_NOTE_LENGTH = 200;
    public static final int MAX_TITLE_LENGTH = 160;
    public static final int MAX_USER_NOTES_LENGTH = 4000;
    private static final int MIN_PASSCODE_LENGTH = 4;
    private static final int MAX_PASSCODE_LENGTH = 32;
    private static final int MAX_SHARE_EXPIRY_DAYS = 365;
    static final Duration STALE_JOB_THRESHOLD = Duration.ofMinutes(6);
    static final String QUEUE_UNAVAILABLE_MESSAGE = "AI 任务队列暂时不可用，已退回本次额度，请稍后重试";
    private static final SecureRandom GENERATION_RANDOM = new SecureRandom();

    private final IntelReportRepository reportRepository;
    private final ReportShareRepository shareRepository;
    private final EventRepository eventRepository;
    private final EventClusterRepository eventClusterRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final RadarDigestService radarDigestService;
    private final UserRepository userRepository;
    private final EffectivePlanService effectivePlanService;
    private final QuotaService quotaService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final RedisStreamPublisher streamPublisher;
    private final ObjectMapper objectMapper;
    private final MarkdownBriefRenderer markdownBriefRenderer;
    private final ComplianceLexiconService complianceLexiconService;
    private final MongoTemplate mongoTemplate;
    private final ReportTemplateRepository reportTemplateRepository;
    private final SecureRandom secureRandom = new SecureRandom();

    @Autowired
    public IntelReportService(
            IntelReportRepository reportRepository,
            ReportShareRepository shareRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            RadarRuleRepository radarRuleRepository,
            RadarDigestService radarDigestService,
            UserRepository userRepository,
            EffectivePlanService effectivePlanService,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RedisStreamPublisher streamPublisher,
            ObjectMapper objectMapper,
            MarkdownBriefRenderer markdownBriefRenderer,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider,
            MongoTemplate mongoTemplate,
            ObjectProvider<ReportTemplateRepository> reportTemplateRepositoryProvider
    ) {
        this(
                reportRepository,
                shareRepository,
                eventRepository,
                eventClusterRepository,
                radarRuleRepository,
                radarDigestService,
                userRepository,
                effectivePlanService,
                quotaService,
                rateLimiter,
                streamPublisher,
                objectMapper,
                markdownBriefRenderer,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                mongoTemplate,
                reportTemplateRepositoryProvider != null ? reportTemplateRepositoryProvider.getIfAvailable() : null
        );
    }

    public IntelReportService(
            IntelReportRepository reportRepository,
            ReportShareRepository shareRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            RadarRuleRepository radarRuleRepository,
            RadarDigestService radarDigestService,
            UserRepository userRepository,
            EffectivePlanService effectivePlanService,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RedisStreamPublisher streamPublisher,
            ObjectMapper objectMapper,
            MarkdownBriefRenderer markdownBriefRenderer,
            ComplianceLexiconService complianceLexiconService,
            MongoTemplate mongoTemplate
    ) {
        this(
                reportRepository,
                shareRepository,
                eventRepository,
                eventClusterRepository,
                radarRuleRepository,
                radarDigestService,
                userRepository,
                effectivePlanService,
                quotaService,
                rateLimiter,
                streamPublisher,
                objectMapper,
                markdownBriefRenderer,
                complianceLexiconService,
                mongoTemplate,
                null
        );
    }

    public IntelReportService(
            IntelReportRepository reportRepository,
            ReportShareRepository shareRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            RadarRuleRepository radarRuleRepository,
            RadarDigestService radarDigestService,
            UserRepository userRepository,
            EffectivePlanService effectivePlanService,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RedisStreamPublisher streamPublisher,
            ObjectMapper objectMapper,
            MarkdownBriefRenderer markdownBriefRenderer,
            ComplianceLexiconService complianceLexiconService,
            MongoTemplate mongoTemplate,
            ReportTemplateRepository reportTemplateRepository
    ) {
        this.reportRepository = reportRepository;
        this.shareRepository = shareRepository;
        this.eventRepository = eventRepository;
        this.eventClusterRepository = eventClusterRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.radarDigestService = radarDigestService;
        this.userRepository = userRepository;
        this.effectivePlanService = effectivePlanService;
        this.quotaService = quotaService;
        this.rateLimiter = rateLimiter;
        this.streamPublisher = streamPublisher;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.markdownBriefRenderer = markdownBriefRenderer;
        this.complianceLexiconService = complianceLexiconService;
        this.mongoTemplate = mongoTemplate;
        this.reportTemplateRepository = reportTemplateRepository;
    }

    public ReportListResponse listReports(AuthenticatedUser user, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(size, 50));
        Page<IntelReportDocument> result = reportRepository.findByUserIdOrderByUpdatedAtDesc(
                user.userId(),
                PageRequest.of(safePage - 1, safeSize)
        );
        List<IntelReportDocument> docs = result.getContent();
        List<String> reportIds = docs.stream().map(IntelReportDocument::reportId).toList();
        Map<String, Long> activeShareCounts = countActiveShares(reportIds);
        DynamicRulesSnapshot rules = dynamicRules();

        List<ReportSummaryItem> items = docs.stream()
                .map(doc -> {
                    String status = doc.effectiveStatus();
                    boolean completed = IntelReportDocument.STATUS_COMPLETED.equals(status);
                    String summary = completed
                            ? sanitizeHeaderText(doc.executiveSummary(), rules, REDACTED_SUMMARY_FALLBACK)
                            : sanitizeOptionalSummary(doc.executiveSummary(), rules);
                    return new ReportSummaryItem(
                            doc.reportId(),
                            sanitizeHeaderText(doc.title(), rules, "专题研报"),
                            doc.templateType(),
                            doc.sourceMode(),
                            doc.sourceRadarId(),
                            doc.sourceEventIds() != null ? doc.sourceEventIds().size() : 0,
                            summary,
                            doc.model(),
                            doc.totalTokens(),
                            doc.costUsd(),
                            doc.costCny(),
                            activeShareCounts.getOrDefault(doc.reportId(), 0L),
                            status,
                            doc.errorCode(),
                            sanitizeErrorMessage(doc.errorMessage(), rules),
                            doc.createdAt(),
                            doc.updatedAt(),
                            doc.customTemplateId(),
                            sanitizeOptionalTemplateName(doc.templateName(), rules),
                            doc.effectiveTriggerType(),
                            doc.writingStyle(),
                            doc.effectiveLengthTier()
                    );
                })
                .toList();

        return new ReportListResponse(items, safePage, safeSize, result.getTotalElements());
    }

    public ReportDetailResponse generateReport(AuthenticatedUser user, GenerateReportRequest request) {
        if (request == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "request body is required");
        }
        String templateType = requireTemplateType(request.templateType());
        String sourceMode = requireSourceMode(request.sourceMode());
        String focusNote = normalizeOptionalText(request.focusNote(), MAX_FOCUS_NOTE_LENGTH, "focus_note");
        String writingStyle = normalizeWritingStyle(request.writingStyle(), "writing_style");
        String lengthTier = normalizeLengthTier(request.lengthTier(), "length_tier");
        String customStyleNote = normalizeCustomStyleNote(request.customStyleNote(), "custom_style_note");
        DynamicRulesSnapshot rules = dynamicRules();

        String customTemplateId = null;
        String templateName = null;
        List<String> customSections = List.of();
        String customTone = null;
        if (TEMPLATE_CUSTOM.equals(templateType)) {
            String rawTplId = request.customTemplateId() != null ? request.customTemplateId().trim() : "";
            if (rawTplId.isEmpty()) {
                throw new PulseHubException(
                        ErrorCode.BAD_REQUEST,
                        "custom_template_id is required when template_type is custom"
                );
            }
            if (reportTemplateRepository == null) {
                throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "模板仓库暂不可用");
            }
            ReportTemplateDocument tpl = reportTemplateRepository.findByTemplateIdAndUserId(rawTplId, user.userId())
                    .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "report template not found"));
            if (tpl.sections() == null || tpl.sections().size() < ReportTemplateService.MIN_SECTIONS) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "自定义模板章节配置无效，请至少配置 2 个章节");
            }
            ReportTemplateService.validateTemplateSafety(
                    tpl.name(), tpl.description(), tpl.sections(), tpl.toneGuide(), tpl.defaultFocusNote(), rules
            );
            customTemplateId = tpl.templateId();
            templateName = tpl.name();
            customSections = List.copyOf(tpl.sections());
            customTone = tpl.toneGuide();
            if (focusNote == null && tpl.defaultFocusNote() != null && !tpl.defaultFocusNote().isBlank()) {
                focusNote = tpl.defaultFocusNote().trim();
            }
        }

        // Sensitive & investment advice check BEFORE rate-limit, quota, and queue enqueue.
        if (focusNote != null) {
            ReportTemplateService.assertFieldAllowed(focusNote, "关注重点", rules);
        }
        if (customStyleNote != null) {
            ReportTemplateService.assertFieldAllowed(customStyleNote, "自定义写作风格", rules);
        }

        String sourceRadarId = null;
        String radarName = null;
        List<String> resolvedEventIds;

        if ("events".equals(sourceMode)) {
            resolvedEventIds = normalizeEventIds(request.eventIds());
        } else {
            String radarId = request.radarId() != null ? request.radarId().trim() : "";
            if (radarId.isEmpty()) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "radar_id is required when source_mode is radar");
            }
            RadarRuleDocument radar = radarRuleRepository.findByRadarIdAndUserId(radarId, user.userId())
                    .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "radar not found"));
            sourceRadarId = radar.radarId();
            radarName = radar.name();
            resolvedEventIds = radarDigestService.resolvePassedRadarEventIds(user.userId(), radar, MAX_REPORT_EVENTS);
            if (resolvedEventIds.isEmpty()) {
                throw new PulseHubException(
                        ErrorCode.BAD_REQUEST,
                        "该雷达暂无可生成研报的已审校关联事件"
                );
            }
        }

        // Fail-Closed verification of EVERY requested event before rate-limit / quota / enqueue.
        Set<String> blockedOrMissing = findBlockedOrMissingEventIds(resolvedEventIds, rules);
        if (!blockedOrMissing.isEmpty()) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "所选事件中包含已下线、未审校或受限内容，请重新选择"
            );
        }

        // Rate limit & quota deduction only after all validations pass.
        if (rateLimiter != null) {
            rateLimiter.checkAllowed(RateLimitPolicies.REPORT_GENERATE, user.userId());
        }
        String effectivePlanTier = resolvePlanTier(user);
        String quotaDay = null;
        if (quotaService != null) {
            QuotaUsageDocument consumed = quotaService.consume(
                    user.userId(), effectivePlanTier, QuotaMetric.RADAR_DIGESTS);
            quotaDay = consumed != null ? consumed.day() : null;
        }

        Instant now = Instant.now();
        String reportId = "rpt_" + randomHex(6);
        String generationId = newGenerationId();
        String workspaceId = resolveWorkspaceId(user);
        String placeholderTitle = buildPlaceholderTitle(radarName, templateType, templateName);

        IntelReportDocument doc = new IntelReportDocument(
                null,
                reportId,
                user.userId(),
                workspaceId,
                placeholderTitle,
                templateType,
                sourceMode,
                sourceRadarId,
                List.copyOf(resolvedEventIds),
                focusNote,
                "",
                List.of(),
                List.of(),
                List.of(),
                null,
                "",
                0,
                0,
                0,
                0.0,
                0.0,
                now,
                now,
                IntelReportDocument.CURRENT_SCHEMA_VERSION,
                IntelReportDocument.STATUS_QUEUED,
                null,
                null,
                radarName,
                quotaDay,
                false,
                customTemplateId,
                templateName,
                customSections,
                customTone,
                IntelReportDocument.TRIGGER_MANUAL,
                false,
                null,
                generationId,
                null,
                writingStyle,
                lengthTier,
                customStyleNote
        );
        IntelReportDocument saved = reportRepository.save(doc);
        publishReportRequestOrRollback(saved, user.userId(), quotaDay);
        return sanitizeReportForRead(saved, rules).detail();
    }

    public ReportDetailResponse retryReport(AuthenticatedUser user, String reportId) {
        IntelReportDocument existing = requireOwnedReport(user.userId(), reportId);
        Instant now = Instant.now();
        Instant staleCutoff = now.minus(STALE_JOB_THRESHOLD);
        if (!isRetryEligible(existing, staleCutoff)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "该研报当前不可重试");
        }

        DynamicRulesSnapshot rules = dynamicRules();
        // Re-verify snapshot template fields, radar name, and focus note before re-enqueueing.
        ReportTemplateService.validateTemplateSafety(
                existing.templateName(),
                null,
                existing.customSections(),
                existing.customTone(),
                existing.focusNote(),
                rules
        );
        ReportTemplateService.assertFieldAllowed(existing.customStyleNote(), "自定义写作风格", rules);
        ReportTemplateService.assertFieldAllowed(existing.radarName(), "雷达名称", rules);
        List<String> eventIds = existing.sourceEventIds();
        if (eventIds == null || eventIds.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "所选事件中包含已下线、未审校或受限内容，请重新选择");
        }
        Set<String> blockedOrMissing = findBlockedOrMissingEventIds(eventIds, rules);
        if (!blockedOrMissing.isEmpty()) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "所选事件中包含已下线、未审校或受限内容，请重新选择"
            );
        }

        if (rateLimiter != null) {
            rateLimiter.checkAllowed(RateLimitPolicies.REPORT_GENERATE, user.userId());
        }
        String effectivePlanTier = resolvePlanTier(user);
        String quotaDay = null;
        if (quotaService != null) {
            QuotaUsageDocument consumed = quotaService.consume(
                    user.userId(), effectivePlanTier, QuotaMetric.RADAR_DIGESTS);
            quotaDay = consumed != null ? consumed.day() : null;
        }

        Criteria retryableCriteria = new Criteria().orOperator(
                Criteria.where("status").is(IntelReportDocument.STATUS_FAILED),
                Criteria.where("status").in(IntelReportDocument.STATUS_QUEUED, IntelReportDocument.STATUS_GENERATING)
                        .and("updated_at").lt(staleCutoff)
        );
        Query casQuery = Query.query(new Criteria().andOperator(
                Criteria.where("report_id").is(existing.reportId()),
                Criteria.where("user_id").is(user.userId()),
                retryableCriteria
        ));
        String nextGenerationId = newGenerationId();
        Update casUpdate = new Update()
                .set("status", IntelReportDocument.STATUS_QUEUED)
                .set("generation_id", nextGenerationId)
                .set("lease_expires_at", null)
                .set("error_code", null)
                .set("error_message", null)
                .set("quota_day", quotaDay)
                .set("quota_refunded", false)
                .set("updated_at", now);

        IntelReportDocument requeued = mongoTemplate.findAndModify(
                casQuery,
                casUpdate,
                FindAndModifyOptions.options().returnNew(true),
                IntelReportDocument.class
        );
        if (requeued == null) {
            refundQuotaSafely(user.userId(), quotaDay);
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "该研报当前不可重试");
        }

        publishReportRequestOrRollback(requeued, user.userId(), quotaDay);
        return sanitizeReportForRead(requeued, rules).detail();
    }

    public ReportDetailResponse getReportDetail(AuthenticatedUser user, String reportId) {
        IntelReportDocument doc = requireOwnedReport(user.userId(), reportId);
        return sanitizeReportForRead(doc, dynamicRules()).detail();
    }

    public ReportDetailResponse updateReport(AuthenticatedUser user, String reportId, UpdateReportRequest request) {
        if (request == null || (request.title() == null && request.userNotes() == null)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "title or user_notes is required");
        }
        IntelReportDocument existing = requireOwnedReport(user.userId(), reportId);
        requireCompletedReport(existing);
        DynamicRulesSnapshot rules = dynamicRules();

        String nextTitle = existing.title();
        if (request.title() != null) {
            String trimmed = request.title().trim();
            if (trimmed.isEmpty()) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "title must not be blank");
            }
            if (trimmed.length() > MAX_TITLE_LENGTH) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "title must not exceed 160 characters");
            }
            ReportTemplateService.assertFieldAllowed(trimmed, "研报标题", rules);
            nextTitle = trimmed;
        }

        String nextUserNotes = existing.userNotes();
        if (request.userNotes() != null) {
            String trimmedNotes = request.userNotes().trim();
            if (trimmedNotes.length() > MAX_USER_NOTES_LENGTH) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "user_notes must not exceed 4000 characters");
            }
            if (!trimmedNotes.isEmpty()) {
                ReportTemplateService.assertFieldAllowed(trimmedNotes, "个人批注", rules);
            }
            nextUserNotes = trimmedNotes.isEmpty() ? null : trimmedNotes;
        }

        IntelReportDocument saved = reportRepository.save(existing.withEdits(nextTitle, nextUserNotes, Instant.now()));
        return sanitizeReportForRead(saved, rules).detail();
    }

    public DeleteReportResponse deleteReport(AuthenticatedUser user, String reportId) {
        IntelReportDocument existing = requireOwnedReport(user.userId(), reportId);
        Instant now = Instant.now();

        // Cascade revoke all active shares for this report.
        if (mongoTemplate != null) {
            Query activeSharesQuery = Query.query(Criteria.where("report_id").is(existing.reportId())
                    .and("status").is(ReportShareDocument.STATUS_ACTIVE));
            Update revokeUpdate = new Update()
                    .set("status", ReportShareDocument.STATUS_REVOKED)
                    .set("revoked_at", now);
            mongoTemplate.updateMulti(activeSharesQuery, revokeUpdate, ReportShareDocument.class);
        }
        reportRepository.delete(existing);
        return new DeleteReportResponse(true, existing.reportId());
    }

    public String exportReportMarkdown(AuthenticatedUser user, String reportId, String format) {
        String normalizedFormat = (format == null || format.isBlank()) ? "markdown" : format.trim().toLowerCase();
        if (!"markdown".equals(normalizedFormat)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "only format=markdown is supported");
        }
        IntelReportDocument doc = requireOwnedReport(user.userId(), reportId);
        requireCompletedReport(doc);
        ReportDetailResponse sanitized = sanitizeReportForRead(doc, dynamicRules()).detail();
        if (quotaService != null) {
            quotaService.consume(user.userId(), resolvePlanTier(user), QuotaMetric.EXPORTS);
        }
        return markdownBriefRenderer.renderReport(sanitized);
    }

    public ReportShareListResponse listShares(AuthenticatedUser user, String reportId) {
        requireOwnedReport(user.userId(), reportId);
        List<ReportShareItem> items = shareRepository
                .findByReportIdAndUserIdOrderByCreatedAtDesc(reportId.trim(), user.userId())
                .stream()
                .map(IntelReportService::toShareItem)
                .toList();
        return new ReportShareListResponse(items);
    }

    public CreateReportShareResponse createShare(
            AuthenticatedUser user,
            String reportId,
            CreateReportShareRequest request
    ) {
        IntelReportDocument report = requireOwnedReport(user.userId(), reportId);
        requireCompletedReport(report);
        Integer expiresInDays = request != null ? request.expiresInDays() : null;
        if (expiresInDays != null && (expiresInDays < 1 || expiresInDays > MAX_SHARE_EXPIRY_DAYS)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "expires_in_days must be between 1 and 365");
        }
        String rawPasscode = (request != null && request.passcode() != null && !request.passcode().isBlank())
                ? request.passcode().trim()
                : null;
        if (rawPasscode != null
                && (rawPasscode.length() < MIN_PASSCODE_LENGTH || rawPasscode.length() > MAX_PASSCODE_LENGTH)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "passcode length must be between 4 and 32");
        }

        Instant now = Instant.now();
        Instant expiresAt = expiresInDays != null ? now.plus(Duration.ofDays(expiresInDays)) : null;
        String shareId = "shr_" + randomHex(6);
        String shareToken = randomHex(32);
        String tokenPrefix = shareToken.substring(0, 8);
        String tokenHash = sha256Hex(shareToken);
        boolean passcodeRequired = rawPasscode != null;
        String passcodeHash = passcodeRequired ? hashPasscode(rawPasscode) : null;

        ReportShareDocument doc = new ReportShareDocument(
                null,
                shareId,
                report.reportId(),
                user.userId(),
                tokenPrefix,
                tokenHash,
                passcodeRequired,
                passcodeHash,
                ReportShareDocument.STATUS_ACTIVE,
                expiresAt,
                0L,
                null,
                null,
                now,
                ReportShareDocument.CURRENT_SCHEMA_VERSION
        );
        ReportShareDocument saved = shareRepository.save(doc);
        return new CreateReportShareResponse(
                shareToken,
                "/share/" + shareToken,
                toShareItem(saved)
        );
    }

    public ReportShareItem revokeShare(AuthenticatedUser user, String reportId, String shareId) {
        requireOwnedReport(user.userId(), reportId);
        String normalizedShareId = shareId != null ? shareId.trim() : "";
        if (normalizedShareId.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "share_id is required");
        }
        ReportShareDocument existing = shareRepository
                .findByShareIdAndReportIdAndUserId(normalizedShareId, reportId.trim(), user.userId())
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "share link not found"));
        if (ReportShareDocument.STATUS_REVOKED.equals(existing.status())) {
            return toShareItem(existing);
        }

        Instant now = Instant.now();
        if (mongoTemplate != null) {
            Query activeQuery = Query.query(Criteria.where("share_id").is(normalizedShareId)
                    .and("report_id").is(reportId.trim())
                    .and("user_id").is(user.userId())
                    .and("status").is(ReportShareDocument.STATUS_ACTIVE));
            Update revokeUpdate = new Update()
                    .set("status", ReportShareDocument.STATUS_REVOKED)
                    .set("revoked_at", now);
            ReportShareDocument revoked = mongoTemplate.findAndModify(
                    activeQuery,
                    revokeUpdate,
                    FindAndModifyOptions.options().returnNew(true),
                    ReportShareDocument.class
            );
            if (revoked != null) {
                return toShareItem(revoked);
            }
        }
        ReportShareDocument fallbackRevoked = new ReportShareDocument(
                existing.id(),
                existing.shareId(),
                existing.reportId(),
                existing.userId(),
                existing.tokenPrefix(),
                existing.tokenHash(),
                existing.passcodeRequired(),
                existing.passcodeHash(),
                ReportShareDocument.STATUS_REVOKED,
                existing.expiresAt(),
                existing.viewCount(),
                existing.lastViewedAt(),
                now,
                existing.createdAt(),
                existing.schemaVersion()
        );
        return toShareItem(shareRepository.save(fallbackRevoked));
    }

    public PublicShareResponse getPublicShare(String token, String clientIp) {
        if (rateLimiter != null) {
            rateLimiter.checkAllowed(RateLimitPolicies.PUBLIC_SHARE, clientIp);
        }
        ReportShareDocument share = requireActiveShare(token);
        if (share.passcodeRequired()) {
            // Never leak report title or body when passcode-locked.
            return new PublicShareResponse(true, true, null, share.expiresAt(), null, null, null);
        }
        IntelReportDocument report = reportRepository.findByReportId(share.reportId())
                .orElseThrow(() -> new PulseHubException(ErrorCode.EVENT_NOT_FOUND, "share link not found"));
        return buildUnlockedPublicShare(share, report);
    }

    public PublicShareResponse unlockPublicShare(String token, String passcode, String clientIp) {
        if (rateLimiter != null) {
            rateLimiter.checkAllowed(RateLimitPolicies.PUBLIC_SHARE, clientIp);
        }
        ReportShareDocument share = requireActiveShare(token);
        if (share.passcodeRequired()) {
            if (passcode == null || passcode.isBlank() || !verifyPasscode(passcode.trim(), share.passcodeHash())) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "访问口令不正确");
            }
        }
        IntelReportDocument report = reportRepository.findByReportId(share.reportId())
                .orElseThrow(() -> new PulseHubException(ErrorCode.EVENT_NOT_FOUND, "share link not found"));
        return buildUnlockedPublicShare(share, report);
    }

    private PublicShareResponse buildUnlockedPublicShare(ReportShareDocument share, IntelReportDocument report) {
        SanitizedReportResult sanitized = sanitizeReportForRead(report, dynamicRules());
        if (sanitized.allSourceEventsBlocked()) {
            throw new PulseHubException(
                    ErrorCode.EVENT_NOT_FOUND,
                    "该分享链接关联的事件已下线，暂不可访问"
            );
        }
        long nextViewCount = incrementViewCount(share);
        ReportDetailResponse detail = sanitized.detail();
        PublicSharedReportDto publicReport = new PublicSharedReportDto(
                detail.title(),
                detail.templateType(),
                detail.executiveSummary(),
                detail.sections(),
                detail.keyTakeaways(),
                detail.citations(),
                detail.sourceEventIds() != null ? detail.sourceEventIds().size() : 0,
                detail.redactedEventCount(),
                detail.redactedNotice(),
                detail.createdAt(),
                detail.updatedAt(),
                detail.customTemplateId(),
                detail.templateName()
        );
        return new PublicShareResponse(
                false,
                share.passcodeRequired(),
                null,
                share.expiresAt(),
                share.createdAt(),
                nextViewCount,
                publicReport
        );
    }

    private SanitizedReportResult sanitizeReportForRead(IntelReportDocument doc, DynamicRulesSnapshot rules) {
        List<String> sourceEventIds = doc.sourceEventIds() != null ? doc.sourceEventIds() : List.of();
        Set<String> candidateEventIds = new LinkedHashSet<>(sourceEventIds);
        if (doc.citations() != null) {
            for (ReportCitation citation : doc.citations()) {
                if (citation != null && citation.eventId() != null && !citation.eventId().isBlank()) {
                    candidateEventIds.add(citation.eventId());
                }
            }
        }

        Set<String> blockedEventIds = findBlockedOrMissingEventIds(candidateEventIds, rules);
        int redactedSourceCount = (int) sourceEventIds.stream()
                .filter(blockedEventIds::contains)
                .distinct()
                .count();
        boolean allSourceEventsBlocked = !sourceEventIds.isEmpty() && redactedSourceCount >= sourceEventIds.stream().distinct().count();

        // Filter out citations linked to blocked/missing events or hitting hard-block rules.
        Set<String> removedCiteIds = new HashSet<>();
        List<ReportCitationDto> safeCitations = new ArrayList<>();
        if (doc.citations() != null) {
            for (ReportCitation citation : doc.citations()) {
                if (citation == null) {
                    continue;
                }
                boolean eventBlocked = citation.eventId() != null
                        && !citation.eventId().isBlank()
                        && blockedEventIds.contains(citation.eventId());
                boolean textBlocked = BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                        rules, citation.sourceName(), citation.title(), citation.verbatimQuote());
                if (eventBlocked || textBlocked) {
                    if (citation.citeId() != null && !citation.citeId().isBlank()) {
                        removedCiteIds.add(citation.citeId());
                    }
                    continue;
                }
                safeCitations.add(new ReportCitationDto(
                        citation.citeId(),
                        citation.articleId(),
                        citation.eventId(),
                        citation.url(),
                        BuiltInSensitiveWordGuard.sanitizeLeaderNames(citation.sourceName()),
                        BuiltInSensitiveWordGuard.sanitizeLeaderNames(citation.title()),
                        BuiltInSensitiveWordGuard.sanitizeLeaderNames(citation.verbatimQuote())
                ));
            }
        }

        List<ReportBulletPointDto> safeTakeaways = sanitizeBullets(doc.keyTakeaways(), blockedEventIds, removedCiteIds, rules);
        List<ReportSectionDto> safeSections = new ArrayList<>();
        if (doc.sections() != null) {
            for (ReportSection section : doc.sections()) {
                if (section == null) {
                    continue;
                }
                String safeHeading = sanitizeHeaderText(section.heading(), rules, "章节内容");
                String safeContent = section.content() == null
                        ? ""
                        : (BuiltInSensitiveWordGuard.hasHardBlockSignal(section.content(), rules)
                                ? REDACTED_SECTION_CONTENT
                                : BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                                        stripRemovedCitationRefs(section.content(), removedCiteIds)));
                List<ReportBulletPointDto> safeSectionBullets = sanitizeBullets(
                        section.bulletPoints(), blockedEventIds, removedCiteIds, rules);
                safeSections.add(new ReportSectionDto(safeHeading, safeContent, safeSectionBullets));
            }
        }

        String status = doc.effectiveStatus();
        boolean completed = IntelReportDocument.STATUS_COMPLETED.equals(status);
        String safeTitle = sanitizeHeaderText(doc.title(), rules, "专题研报");
        String safeSummary = completed
                ? (BuiltInSensitiveWordGuard.hasHardBlockSignal(doc.executiveSummary(), rules)
                        ? REDACTED_SUMMARY_FALLBACK
                        : BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                                stripRemovedCitationRefs(doc.executiveSummary(), removedCiteIds)))
                : sanitizeOptionalSummary(doc.executiveSummary(), rules);
        String safeFocusNote = doc.focusNote() == null
                ? null
                : (BuiltInSensitiveWordGuard.hasHardBlockSignal(doc.focusNote(), rules)
                        ? "该关注重点涉及受限内容，已依规遮蔽"
                        : BuiltInSensitiveWordGuard.sanitizeLeaderNames(doc.focusNote()));
        String safeCustomStyleNote = doc.customStyleNote() == null
                ? null
                : (BuiltInSensitiveWordGuard.hasHardBlockSignal(doc.customStyleNote(), rules)
                        ? "该自定义写作风格涉及受限内容，已依规遮蔽"
                        : BuiltInSensitiveWordGuard.sanitizeLeaderNames(doc.customStyleNote()));
        String safeUserNotes = doc.userNotes() == null
                ? null
                : (BuiltInSensitiveWordGuard.hasHardBlockSignal(doc.userNotes(), rules)
                        ? "该批注涉及受限内容，已依规遮蔽"
                        : BuiltInSensitiveWordGuard.sanitizeLeaderNames(doc.userNotes()));

        String redactedNotice = redactedSourceCount > 0
                ? "已依规遮蔽 " + redactedSourceCount + " 个已下线或受限关联事件的相关内容与引用。"
                : null;

        ReportDetailResponse detail = new ReportDetailResponse(
                doc.reportId(),
                safeTitle,
                doc.templateType(),
                doc.sourceMode(),
                doc.sourceRadarId(),
                sourceEventIds,
                safeFocusNote,
                safeSummary,
                safeSections,
                safeTakeaways,
                safeCitations,
                safeUserNotes,
                doc.model(),
                doc.promptTokens(),
                doc.completionTokens(),
                doc.totalTokens(),
                doc.costUsd(),
                doc.costCny(),
                redactedSourceCount,
                redactedNotice,
                status,
                doc.errorCode(),
                sanitizeErrorMessage(doc.errorMessage(), rules),
                doc.createdAt(),
                doc.updatedAt(),
                doc.customTemplateId(),
                sanitizeOptionalTemplateName(doc.templateName(), rules),
                doc.effectiveTriggerType(),
                doc.writingStyle(),
                doc.effectiveLengthTier(),
                safeCustomStyleNote
        );
        return new SanitizedReportResult(detail, allSourceEventsBlocked);
    }

    private Set<String> findBlockedOrMissingEventIds(Collection<String> eventIds, DynamicRulesSnapshot rules) {
        return findBlockedOrMissingEventIds(eventIds, rules, eventRepository, eventClusterRepository);
    }

    static Set<String> findBlockedOrMissingEventIds(
            Collection<String> eventIds,
            DynamicRulesSnapshot rules,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository
    ) {
        if (eventIds == null || eventIds.isEmpty()) {
            return Set.of();
        }
        Set<String> blocked = new HashSet<>();

        Map<String, EventClusterDocument> clusterById = new HashMap<>();
        if (eventClusterRepository != null) {
            List<EventClusterDocument> clusters = eventClusterRepository.findByClusterIdIn(eventIds);
            if (clusters != null) {
                for (EventClusterDocument cluster : clusters) {
                    if (cluster != null && cluster.clusterId() != null) {
                        clusterById.put(cluster.clusterId(), cluster);
                        if (!SafetyStatus.isPassed(cluster.safetyStatus())
                                || BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, cluster.representativeTitle())) {
                            blocked.add(cluster.clusterId());
                        }
                    }
                }
            }
        }

        List<EventDocument> passedEvents = eventRepository.findByEventIdInAndSafetyStatus(
                eventIds, SafetyStatus.PASSED.getValue());
        Map<String, EventDocument> passedEventById = new HashMap<>();
        Set<String> secondaryClusterIds = new HashSet<>();
        if (passedEvents != null) {
            for (EventDocument event : passedEvents) {
                if (event == null || event.eventId() == null) {
                    continue;
                }
                if (!SafetyStatus.isPassed(event.safetyStatus())
                        || BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, event.title(), event.summaryLead())) {
                    blocked.add(event.eventId());
                    continue;
                }
                passedEventById.put(event.eventId(), event);
                if (event.clusterId() != null && !event.clusterId().isBlank()
                        && !clusterById.containsKey(event.clusterId())) {
                    secondaryClusterIds.add(event.clusterId());
                }
            }
        }

        if (!secondaryClusterIds.isEmpty() && eventClusterRepository != null) {
            List<EventClusterDocument> extraClusters = eventClusterRepository.findByClusterIdIn(secondaryClusterIds);
            if (extraClusters != null) {
                for (EventClusterDocument cluster : extraClusters) {
                    if (cluster != null && cluster.clusterId() != null) {
                        clusterById.put(cluster.clusterId(), cluster);
                    }
                }
            }
        }

        for (String eventId : eventIds) {
            if (blocked.contains(eventId)) {
                continue;
            }
            EventDocument event = passedEventById.get(eventId);
            if (event == null) {
                blocked.add(eventId);
                continue;
            }
            EventClusterDocument cluster = event.clusterId() != null ? clusterById.get(event.clusterId()) : null;
            if (cluster != null && (!SafetyStatus.isPassed(cluster.safetyStatus())
                    || BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, cluster.representativeTitle()))) {
                blocked.add(eventId);
            }
        }
        return blocked;
    }

    private static List<ReportBulletPointDto> sanitizeBullets(
            List<ReportBulletPoint> bullets,
            Set<String> blockedEventIds,
            Set<String> removedCiteIds,
            DynamicRulesSnapshot rules
    ) {
        if (bullets == null || bullets.isEmpty()) {
            return List.of();
        }
        List<ReportBulletPointDto> result = new ArrayList<>(bullets.size());
        for (ReportBulletPoint bp : bullets) {
            if (bp == null) {
                continue;
            }
            boolean eventBlocked = bp.eventId() != null && !bp.eventId().isBlank()
                    && blockedEventIds.contains(bp.eventId());
            boolean citeBlocked = bp.citeId() != null && !bp.citeId().isBlank()
                    && removedCiteIds.contains(bp.citeId());
            boolean textBlocked = BuiltInSensitiveWordGuard.hasHardBlockSignal(bp.text(), rules);
            if (eventBlocked || citeBlocked || textBlocked) {
                result.add(new ReportBulletPointDto(REDACTED_PLACEHOLDER, null, null));
                continue;
            }
            String safeText = BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                    stripRemovedCitationRefs(bp.text(), removedCiteIds));
            result.add(new ReportBulletPointDto(safeText, bp.citeId(), bp.eventId()));
        }
        return result;
    }

    private static String stripRemovedCitationRefs(String text, Set<String> removedCiteIds) {
        if (text == null || text.isEmpty() || removedCiteIds == null || removedCiteIds.isEmpty()) {
            return text == null ? "" : text;
        }
        java.util.regex.Matcher blockMatcher = EditorialTextUtils.CITE_BLOCK_PATTERN.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (blockMatcher.find()) {
            boolean fullWidth = blockMatcher.group(2) != null;
            String inner = fullWidth ? blockMatcher.group(2) : blockMatcher.group(1);
            java.util.regex.Matcher idMatcher = EditorialTextUtils.SINGLE_CITE_ID_PATTERN.matcher(inner);
            List<String> kept = new ArrayList<>();
            while (idMatcher.find()) {
                String id = idMatcher.group();
                if (!removedCiteIds.contains(id) && !kept.contains(id)) {
                    kept.add(id);
                }
            }
            String replacement;
            if (kept.isEmpty()) {
                replacement = "";
            } else if (fullWidth) {
                replacement = "【" + String.join("、", kept) + "】";
            } else {
                replacement = "[" + String.join(", ", kept) + "]";
            }
            blockMatcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        blockMatcher.appendTail(sb);
        String cleaned = EditorialTextUtils.SPACE_BEFORE_CJK_PUNCT.matcher(sb.toString()).replaceAll("$1");
        return cleaned.replaceAll("[ \\t]{2,}", " ").trim();
    }

    private static String sanitizeHeaderText(String text, DynamicRulesSnapshot rules, String fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        if (BuiltInSensitiveWordGuard.hasHardBlockSignal(text, rules)) {
            return fallback;
        }
        return BuiltInSensitiveWordGuard.sanitizeLeaderNames(text);
    }

    private ReportShareDocument requireActiveShare(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND, "share link not found");
        }
        String tokenHash = sha256Hex(rawToken.trim());
        ReportShareDocument share = shareRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new PulseHubException(ErrorCode.EVENT_NOT_FOUND, "share link not found"));
        if (!share.isActive() || share.isExpiredAt(Instant.now())) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND, "share link has expired or been revoked");
        }
        return share;
    }

    private long incrementViewCount(ReportShareDocument share) {
        if (mongoTemplate == null) {
            return share.viewCount() + 1L;
        }
        Instant now = Instant.now();
        ReportShareDocument updated = mongoTemplate.findAndModify(
                Query.query(Criteria.where("share_id").is(share.shareId())),
                new Update().inc("view_count", 1L).set("last_viewed_at", now),
                FindAndModifyOptions.options().returnNew(true),
                ReportShareDocument.class
        );
        return updated != null ? updated.viewCount() : share.viewCount() + 1L;
    }

    private IntelReportDocument requireOwnedReport(String userId, String reportId) {
        if (reportId == null || reportId.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "report_id is required");
        }
        return reportRepository.findByReportIdAndUserId(reportId.trim(), userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "report not found"));
    }

    private Map<String, Long> countActiveShares(List<String> reportIds) {
        if (reportIds == null || reportIds.isEmpty()) {
            return Map.of();
        }
        List<ReportShareDocument> active = shareRepository.findByReportIdInAndStatus(
                reportIds, ReportShareDocument.STATUS_ACTIVE);
        if (active == null || active.isEmpty()) {
            return Map.of();
        }
        Instant now = Instant.now();
        return active.stream()
                .filter(s -> !s.isExpiredAt(now))
                .collect(Collectors.groupingBy(ReportShareDocument::reportId, Collectors.counting()));
    }

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
    }

    private String resolvePlanTier(AuthenticatedUser user) {
        if (effectivePlanService == null) {
            return EffectivePlanService.PLAN_PRO.equalsIgnoreCase(user.planTier())
                    ? EffectivePlanService.PLAN_PRO
                    : EffectivePlanService.PLAN_FREE;
        }
        return effectivePlanService.resolvePlanTier(user.userId(), user.planTier());
    }

    private String resolveWorkspaceId(AuthenticatedUser user) {
        if (userRepository == null) {
            return user.userId();
        }
        return userRepository.findByUserId(user.userId())
                .map(UserDocument::workspaceId)
                .filter(id -> id != null && !id.isBlank())
                .orElse(user.userId());
    }

    private String randomHex(int byteLength) {
        byte[] bytes = new byte[byteLength];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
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

    public String hashPasscode(String rawPasscode) {
        String salt = randomHex(16);
        String digest = sha256Hex(salt + rawPasscode);
        return salt + ":" + digest;
    }

    public static boolean verifyPasscode(String rawPasscode, String storedHash) {
        if (rawPasscode == null || storedHash == null || storedHash.isBlank()) {
            return false;
        }
        int sep = storedHash.indexOf(':');
        if (sep <= 0 || sep >= storedHash.length() - 1) {
            return false;
        }
        String salt = storedHash.substring(0, sep);
        String expectedHex = storedHash.substring(sep + 1);
        String actualHex = sha256Hex(salt + rawPasscode);
        return MessageDigest.isEqual(
                expectedHex.getBytes(StandardCharsets.UTF_8),
                actualHex.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static ReportShareItem toShareItem(ReportShareDocument doc) {
        return new ReportShareItem(
                doc.shareId(),
                doc.reportId(),
                doc.tokenPrefix(),
                doc.passcodeRequired(),
                doc.status(),
                doc.expiresAt(),
                doc.viewCount(),
                doc.lastViewedAt(),
                doc.revokedAt(),
                doc.createdAt()
        );
    }

    private static String requireTemplateType(String raw) {
        String normalized = raw == null ? "" : raw.trim();
        if (!VALID_TEMPLATES.contains(normalized)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "template_type must be one of weekly_brief, competitor_watch, event_retrospective, policy_compliance, custom"
            );
        }
        return normalized;
    }

    private static String requireSourceMode(String raw) {
        String normalized = raw == null ? "" : raw.trim();
        if (!VALID_SOURCE_MODES.contains(normalized)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "source_mode must be events or radar");
        }
        return normalized;
    }

    private static List<String> normalizeEventIds(List<String> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "event_ids must contain 1 to 12 event IDs");
        }
        LinkedHashSet<String> deduped = new LinkedHashSet<>();
        for (String raw : rawIds) {
            if (raw != null && !raw.isBlank()) {
                deduped.add(raw.trim());
            }
        }
        if (deduped.isEmpty() || deduped.size() > MAX_REPORT_EVENTS) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "event_ids must contain 1 to 12 event IDs");
        }
        return List.copyOf(deduped);
    }

    private static String normalizeOptionalText(String raw, int maxLen, String fieldName) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > maxLen) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, fieldName + " must not exceed " + maxLen + " characters");
        }
        return trimmed;
    }

    public static String normalizeWritingStyle(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (!VALID_WRITING_STYLES.contains(normalized)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    fieldName + " must be one of executive, analyst, newsletter, plain"
            );
        }
        return normalized;
    }

    public static String normalizeLengthTier(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_LENGTH_TIER;
        }
        String normalized = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (!VALID_LENGTH_TIERS.contains(normalized)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    fieldName + " must be one of concise, standard, deep"
            );
        }
        return normalized;
    }

    public static String normalizeCustomStyleNote(String raw, String fieldName) {
        return normalizeOptionalText(raw, MAX_CUSTOM_STYLE_NOTE_LENGTH, fieldName);
    }

    static String newGenerationId() {
        byte[] bytes = new byte[6];
        GENERATION_RANDOM.nextBytes(bytes);
        return "gen_" + HexFormat.of().formatHex(bytes);
    }

    static Map<String, Object> buildReportRequestPayload(IntelReportDocument doc, String userId, String quotaDay) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("report_id", doc.reportId());
        payload.put("user_id", userId);
        payload.put("template_type", doc.templateType());
        payload.put("event_ids", doc.sourceEventIds() != null ? doc.sourceEventIds() : List.of());
        payload.put("radar_name", doc.radarName());
        payload.put("focus_note", doc.focusNote());
        payload.put("quota_day", quotaDay);
        if (doc.generationId() != null && !doc.generationId().isBlank()) {
            payload.put("generation_id", doc.generationId());
        }
        if (doc.customTemplateId() != null && !doc.customTemplateId().isBlank()) {
            payload.put("custom_template_id", doc.customTemplateId());
        }
        if (doc.templateName() != null && !doc.templateName().isBlank()) {
            payload.put("template_name", doc.templateName());
        }
        if (doc.customSections() != null && !doc.customSections().isEmpty()) {
            payload.put("custom_sections", doc.customSections());
        }
        if (doc.customTone() != null && !doc.customTone().isBlank()) {
            payload.put("custom_tone", doc.customTone());
        }
        if (doc.writingStyle() != null && !doc.writingStyle().isBlank()) {
            payload.put("writing_style", doc.writingStyle().trim());
        }
        if (doc.lengthTier() != null && !doc.lengthTier().isBlank()) {
            payload.put("length_tier", doc.lengthTier().trim());
        }
        if (doc.customStyleNote() != null && !doc.customStyleNote().isBlank()) {
            payload.put("custom_style_note", doc.customStyleNote().trim());
        }
        return payload;
    }

    void publishReportRequestOrRollback(IntelReportDocument doc, String userId, String quotaDay) {
        try {
            if (streamPublisher == null) {
                throw new IllegalStateException("RedisStreamPublisher is not configured");
            }
            Map<String, Object> payload = buildReportRequestPayload(doc, userId, quotaDay);
            String payloadJson = objectMapper.writeValueAsString(payload);
            StreamEnvelope envelope = StreamEnvelope.aiRequest("report.generate", null, payloadJson);
            streamPublisher.publish(StreamTopics.REPORT_REQUESTS, envelope);
        } catch (JsonProcessingException | RuntimeException ex) {
            markQueuePublishFailed(doc.reportId(), userId, doc.generationId());
            refundQuotaSafely(userId, quotaDay);
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, QUEUE_UNAVAILABLE_MESSAGE, ex);
        }
    }

    private void markQueuePublishFailed(String reportId, String userId, String generationId) {
        try {
            if (mongoTemplate != null) {
                Criteria criteria = Criteria.where("report_id").is(reportId)
                        .and("user_id").is(userId);
                if (generationId != null && !generationId.isBlank()) {
                    criteria = criteria.and("generation_id").is(generationId);
                }
                mongoTemplate.updateFirst(
                        Query.query(criteria),
                        new Update()
                                .set("status", IntelReportDocument.STATUS_FAILED)
                                .set("error_code", ErrorCode.DEPENDENCY_UNAVAILABLE.name())
                                .set("error_message", QUEUE_UNAVAILABLE_MESSAGE)
                                .set("quota_refunded", true)
                                .set("updated_at", Instant.now()),
                        IntelReportDocument.class
                );
            }
        } catch (RuntimeException ignored) {
            // Best-effort status update; still refund quota and propagate 503.
        }
    }

    private void refundQuotaSafely(String userId, String quotaDay) {
        if (quotaService != null && quotaDay != null && !quotaDay.isBlank()) {
            try {
                quotaService.refund(userId, quotaDay, QuotaMetric.RADAR_DIGESTS);
            } catch (RuntimeException ignored) {
                // Avoid masking the primary failure response.
            }
        }
    }

    private static boolean isRetryEligible(IntelReportDocument doc, Instant staleCutoff) {
        String status = doc.effectiveStatus();
        if (IntelReportDocument.STATUS_FAILED.equals(status)) {
            return true;
        }
        return (IntelReportDocument.STATUS_QUEUED.equals(status)
                || IntelReportDocument.STATUS_GENERATING.equals(status))
                && doc.updatedAt() != null
                && doc.updatedAt().isBefore(staleCutoff);
    }

    private static void requireCompletedReport(IntelReportDocument doc) {
        if (!IntelReportDocument.STATUS_COMPLETED.equals(doc.effectiveStatus())) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "仅已生成完成的研报支持该操作");
        }
    }

    static String buildPlaceholderTitle(String radarName, String templateType, String templateName) {
        String labelSource;
        if (radarName != null && !radarName.isBlank()) {
            labelSource = BuiltInSensitiveWordGuard.sanitizeLeaderNames(radarName.trim());
        } else if (templateName != null && !templateName.isBlank()) {
            labelSource = BuiltInSensitiveWordGuard.sanitizeLeaderNames(templateName.trim());
        } else {
            labelSource = EditorialTextUtils.reportTemplateDisplayName(templateType, null);
        }
        return labelSource + "（生成中…）";
    }

    private static String sanitizeOptionalTemplateName(String raw, DynamicRulesSnapshot rules) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (BuiltInSensitiveWordGuard.hasHardBlockSignal(raw, rules)) {
            return "自定义研报";
        }
        return BuiltInSensitiveWordGuard.sanitizeLeaderNames(raw.trim());
    }

    private static String sanitizeOptionalSummary(String raw, DynamicRulesSnapshot rules) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return sanitizeHeaderText(raw, rules, REDACTED_SUMMARY_FALLBACK);
    }

    private static String sanitizeErrorMessage(String raw, DynamicRulesSnapshot rules) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (BuiltInSensitiveWordGuard.hasHardBlockSignal(raw, rules)) {
            return "研报生成失败，请稍后重试";
        }
        return BuiltInSensitiveWordGuard.sanitizeLeaderNames(raw);
    }

    private record SanitizedReportResult(ReportDetailResponse detail, boolean allSourceEventsBlocked) {
    }
}
