package com.pulsehub.api.service;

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
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.IntelReportDocument;
import com.pulsehub.api.domain.IntelReportDocument.ReportBulletPoint;
import com.pulsehub.api.domain.IntelReportDocument.ReportCitation;
import com.pulsehub.api.domain.IntelReportDocument.ReportSection;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.ReportShareDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.AiRpcClient.IntelReportRpcData;
import com.pulsehub.api.messaging.AiRpcClient.IntelReportRpcRequest;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.IntelReportRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.ReportShareRepository;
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
            "policy_compliance"
    );
    public static final Set<String> VALID_SOURCE_MODES = Set.of("events", "radar");
    public static final String REDACTED_PLACEHOLDER = "该关联事件已下线，相关内容已依规遮蔽";
    public static final String REDACTED_SECTION_CONTENT = "该段落涉及已下线或受限内容，已依规遮蔽";
    public static final String REDACTED_SUMMARY_FALLBACK = "部分关联事件已下线，相关摘要已依规遮蔽";
    public static final int MAX_REPORT_EVENTS = 12;
    public static final int MAX_FOCUS_NOTE_LENGTH = 500;
    public static final int MAX_TITLE_LENGTH = 160;
    public static final int MAX_USER_NOTES_LENGTH = 4000;
    private static final int MIN_PASSCODE_LENGTH = 4;
    private static final int MAX_PASSCODE_LENGTH = 32;
    private static final int MAX_SHARE_EXPIRY_DAYS = 365;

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
    private final AiRpcClient aiRpcClient;
    private final MarkdownBriefRenderer markdownBriefRenderer;
    private final ComplianceLexiconService complianceLexiconService;
    private final MongoTemplate mongoTemplate;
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
            AiRpcClient aiRpcClient,
            MarkdownBriefRenderer markdownBriefRenderer,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider,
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
                aiRpcClient,
                markdownBriefRenderer,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                mongoTemplate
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
            AiRpcClient aiRpcClient,
            MarkdownBriefRenderer markdownBriefRenderer,
            ComplianceLexiconService complianceLexiconService,
            MongoTemplate mongoTemplate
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
        this.aiRpcClient = aiRpcClient;
        this.markdownBriefRenderer = markdownBriefRenderer;
        this.complianceLexiconService = complianceLexiconService;
        this.mongoTemplate = mongoTemplate;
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
                .map(doc -> new ReportSummaryItem(
                        doc.reportId(),
                        sanitizeHeaderText(doc.title(), rules, "专题研报"),
                        doc.templateType(),
                        doc.sourceMode(),
                        doc.sourceRadarId(),
                        doc.sourceEventIds() != null ? doc.sourceEventIds().size() : 0,
                        sanitizeHeaderText(doc.executiveSummary(), rules, REDACTED_SUMMARY_FALLBACK),
                        doc.model(),
                        doc.totalTokens(),
                        doc.costUsd(),
                        doc.costCny(),
                        activeShareCounts.getOrDefault(doc.reportId(), 0L),
                        doc.createdAt(),
                        doc.updatedAt()
                ))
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

        // Sensitive check BEFORE rate-limit, quota, and AI RPC.
        DynamicRulesSnapshot rules = dynamicRules();
        if (focusNote != null && BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(focusNote, rules)) {
            throw new PulseHubException(
                    ErrorCode.CONTENT_MODERATION_BLOCKED,
                    "输入内容「关注重点」包含受限或违规词汇，请修改后重试"
            );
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

        // Fail-Closed verification of EVERY requested event before rate-limit / quota / RPC.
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
        if (quotaService != null) {
            quotaService.consume(user.userId(), effectivePlanTier, QuotaMetric.RADAR_DIGESTS);
        }

        IntelReportRpcData rpcData = aiRpcClient.requestIntelReport(new IntelReportRpcRequest(
                user.userId(),
                templateType,
                resolvedEventIds,
                radarName,
                focusNote,
                null
        ));

        Instant now = Instant.now();
        String reportId = "rpt_" + randomHex(6);
        String workspaceId = resolveWorkspaceId(user);
        List<String> persistedEventIds = (rpcData.sourceEventIds() != null && !rpcData.sourceEventIds().isEmpty())
                ? rpcData.sourceEventIds()
                : resolvedEventIds;

        IntelReportDocument doc = new IntelReportDocument(
                null,
                reportId,
                user.userId(),
                workspaceId,
                nonBlankOrDefault(rpcData.title(), "情报研报"),
                templateType,
                sourceMode,
                sourceRadarId,
                List.copyOf(persistedEventIds),
                focusNote,
                nonBlankOrDefault(rpcData.executiveSummary(), ""),
                toDomainSections(rpcData.sections()),
                toDomainBullets(rpcData.keyTakeaways()),
                toDomainCitations(rpcData.citations()),
                null,
                nonBlankOrDefault(rpcData.model(), "unknown"),
                Math.max(0, rpcData.promptTokens()),
                Math.max(0, rpcData.completionTokens()),
                Math.max(0, rpcData.totalTokens()),
                Math.max(0.0, rpcData.costUsd()),
                Math.max(0.0, rpcData.costCny()),
                now,
                now,
                IntelReportDocument.CURRENT_SCHEMA_VERSION
        );
        IntelReportDocument saved = reportRepository.save(doc);
        return sanitizeReportForRead(saved, rules).detail();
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
            if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(trimmed, rules)) {
                throw new PulseHubException(
                        ErrorCode.CONTENT_MODERATION_BLOCKED,
                        "输入内容「研报标题」包含受限或违规词汇，请修改后重试"
                );
            }
            nextTitle = trimmed;
        }

        String nextUserNotes = existing.userNotes();
        if (request.userNotes() != null) {
            String trimmedNotes = request.userNotes().trim();
            if (trimmedNotes.length() > MAX_USER_NOTES_LENGTH) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "user_notes must not exceed 4000 characters");
            }
            if (!trimmedNotes.isEmpty() && BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(trimmedNotes, rules)) {
                throw new PulseHubException(
                        ErrorCode.CONTENT_MODERATION_BLOCKED,
                        "输入内容「个人批注」包含受限或违规词汇，请修改后重试"
                );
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
                detail.updatedAt()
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

        String safeTitle = sanitizeHeaderText(doc.title(), rules, "专题研报");
        String safeSummary = BuiltInSensitiveWordGuard.hasHardBlockSignal(doc.executiveSummary(), rules)
                ? REDACTED_SUMMARY_FALLBACK
                : BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                        stripRemovedCitationRefs(doc.executiveSummary(), removedCiteIds));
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
                doc.focusNote(),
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
                doc.createdAt(),
                doc.updatedAt()
        );
        return new SanitizedReportResult(detail, allSourceEventsBlocked);
    }

    private Set<String> findBlockedOrMissingEventIds(Collection<String> eventIds, DynamicRulesSnapshot rules) {
        if (eventIds == null || eventIds.isEmpty()) {
            return Set.of();
        }
        Set<String> blocked = new HashSet<>();

        List<EventClusterDocument> clusters = eventClusterRepository.findByClusterIdIn(eventIds);
        Map<String, EventClusterDocument> clusterById = new HashMap<>();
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

        if (!secondaryClusterIds.isEmpty()) {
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

    private static final java.util.regex.Pattern INLINE_CITE_BLOCK = java.util.regex.Pattern.compile(
            "\\[\\s*(A\\d+-S\\d+(?:\\s*[,，、;；\\s]\\s*A\\d+-S\\d+)*)\\s*\\]"
    );
    private static final java.util.regex.Pattern SINGLE_CITE_ID = java.util.regex.Pattern.compile("A\\d+-S\\d+");

    private static String stripRemovedCitationRefs(String text, Set<String> removedCiteIds) {
        if (text == null || text.isEmpty() || removedCiteIds == null || removedCiteIds.isEmpty()) {
            return text == null ? "" : text;
        }
        java.util.regex.Matcher blockMatcher = INLINE_CITE_BLOCK.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (blockMatcher.find()) {
            java.util.regex.Matcher idMatcher = SINGLE_CITE_ID.matcher(blockMatcher.group(1));
            List<String> kept = new ArrayList<>();
            while (idMatcher.find()) {
                String id = idMatcher.group();
                if (!removedCiteIds.contains(id) && !kept.contains(id)) {
                    kept.add(id);
                }
            }
            String replacement = kept.isEmpty() ? "" : "[" + String.join(", ", kept) + "]";
            blockMatcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        blockMatcher.appendTail(sb);
        return sb.toString()
                .replaceAll("[ \\t]+([。！？，；：、])", "$1")
                .replaceAll("[ \\t]{2,}", " ")
                .trim();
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

    private static List<ReportBulletPoint> toDomainBullets(List<ReportBulletPointDto> dtos) {
        if (dtos == null || dtos.isEmpty()) {
            return List.of();
        }
        return dtos.stream()
                .filter(d -> d != null && d.text() != null && !d.text().isBlank())
                .map(d -> new ReportBulletPoint(d.text().trim(), d.citeId(), d.eventId()))
                .toList();
    }

    private static List<ReportSection> toDomainSections(List<ReportSectionDto> dtos) {
        if (dtos == null || dtos.isEmpty()) {
            return List.of();
        }
        return dtos.stream()
                .filter(d -> d != null)
                .map(d -> new ReportSection(
                        nonBlankOrDefault(d.heading(), "核心分析"),
                        d.content() != null ? d.content().trim() : "",
                        toDomainBullets(d.bulletPoints())
                ))
                .toList();
    }

    private static List<ReportCitation> toDomainCitations(List<ReportCitationDto> dtos) {
        if (dtos == null || dtos.isEmpty()) {
            return List.of();
        }
        return dtos.stream()
                .filter(d -> d != null && d.citeId() != null && !d.citeId().isBlank())
                .map(d -> new ReportCitation(
                        d.citeId(),
                        d.articleId(),
                        d.eventId(),
                        d.url(),
                        d.sourceName(),
                        d.title(),
                        d.verbatimQuote()
                ))
                .toList();
    }

    private static String requireTemplateType(String raw) {
        String normalized = raw == null ? "" : raw.trim();
        if (!VALID_TEMPLATES.contains(normalized)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "template_type must be one of weekly_brief, competitor_watch, event_retrospective, policy_compliance"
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

    private static String nonBlankOrDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private record SanitizedReportResult(ReportDetailResponse detail, boolean allSourceEventsBlocked) {
    }
}
