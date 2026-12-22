package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.QaAskRequest;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.api.dto.QaKeyPointDto;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.QaLogDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.QaLogRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * Orchestrates In-Corpus Cited AI Q&A across global, channel, event, and radar scopes.
 * Enforces Fail-Closed pre-checks before rate limiting, quota consumption, and RPC dispatch.
 */
@Service
public class QaService {

    private static final int MIN_QUESTION_LEN = 2;
    private static final int MAX_QUESTION_LEN = 300;
    private static final int MAX_RADAR_CONTEXT_EVENTS = 20;
    private static final int DEFAULT_HISTORY_LIMIT = 10;
    private static final int MAX_HISTORY_LIMIT = 20;
    private static final Set<String> VALID_SCOPES = Set.of("global", "channel", "event", "radar");

    private final EventRepository eventRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final QaLogRepository qaLogRepository;
    private final RadarWorkspaceService radarWorkspaceService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final QuotaService quotaService;
    private final AiRpcClient aiRpcClient;

    public QaService(
            EventRepository eventRepository,
            RadarRuleRepository radarRuleRepository,
            QaLogRepository qaLogRepository,
            RadarWorkspaceService radarWorkspaceService,
            SlidingWindowRateLimiter rateLimiter,
            QuotaService quotaService,
            AiRpcClient aiRpcClient
    ) {
        this.eventRepository = eventRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.qaLogRepository = qaLogRepository;
        this.radarWorkspaceService = radarWorkspaceService;
        this.rateLimiter = rateLimiter;
        this.quotaService = quotaService;
        this.aiRpcClient = aiRpcClient;
    }

    public QaAskResponse ask(AuthenticatedUser user, QaAskRequest request) {
        String question = request.question() == null ? "" : request.question().trim();
        if (question.length() < MIN_QUESTION_LEN || question.length() > MAX_QUESTION_LEN) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "question must be between 2 and 300 characters"
            );
        }

        if (BuiltInSensitiveWordGuard.hasHardBlockSignal(question)) {
            return new QaAskResponse(
                    "qa_refused_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                    request.scopeType() == null ? "global" : request.scopeType().trim().toLowerCase(Locale.ROOT),
                    normalizeBlankToNull(request.scopeId()),
                    "",
                    "该问题涉及受限内容，无法基于站内信源回答。",
                    List.of(),
                    List.of(),
                    false,
                    "refused",
                    Instant.now()
            );
        }

        String scopeType = request.scopeType() == null
                ? ""
                : request.scopeType().trim().toLowerCase(Locale.ROOT);
        if (!VALID_SCOPES.contains(scopeType)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "scope_type must be one of: global, channel, event, radar"
            );
        }

        String scopeId = normalizeBlankToNull(request.scopeId());
        String channelKey = null;
        List<String> radarEventIds = List.of();

        switch (scopeType) {
            case "global" -> scopeId = null;
            case "channel" -> {
                if (scopeId == null) {
                    throw new PulseHubException(ErrorCode.BAD_REQUEST, "scope_id is required for channel scope");
                }
                channelKey = scopeId;
            }
            case "event" -> {
                if (scopeId == null) {
                    throw new PulseHubException(ErrorCode.BAD_REQUEST, "scope_id is required for event scope");
                }
                boolean passed = eventRepository
                        .findByEventIdAndSafetyStatus(scopeId, SafetyStatus.PASSED.getValue())
                        .filter(event -> SafetyStatus.isPassed(event.safetyStatus()))
                        .isPresent();
                if (!passed) {
                    throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
                }
            }
            case "radar" -> {
                if (scopeId == null) {
                    throw new PulseHubException(ErrorCode.BAD_REQUEST, "scope_id is required for radar scope");
                }
                RadarRuleDocument radar = radarRuleRepository.findByRadarIdAndUserId(scopeId, user.userId())
                        .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "radar not found"));
                radarEventIds = radarWorkspaceService
                        .resolvePassedRadarEventIds(user.userId(), radar, MAX_RADAR_CONTEXT_EVENTS);
            }
            default -> throw new PulseHubException(ErrorCode.BAD_REQUEST, "unsupported scope_type");
        }

        rateLimiter.checkAllowed(RateLimitPolicies.AI_QA, user.userId());
        quotaService.consume(user.userId(), user.planTier(), QuotaMetric.AI_QA);

        QaAskResponse response = aiRpcClient.requestQaAsk(new AiRpcClient.QaAskRpcRequest(
                user.userId(),
                scopeType,
                scopeId,
                question,
                channelKey,
                radarEventIds,
                null
        ));
        return sanitizeQaResponse(enrichEventScopeCitations(response, scopeType, scopeId));
    }

    public List<QaAskResponse> listHistory(
            AuthenticatedUser user,
            String scopeType,
            String scopeId,
            int limit
    ) {
        String normalizedScope = (scopeType == null || scopeType.isBlank())
                ? "global"
                : scopeType.trim().toLowerCase(Locale.ROOT);
        if (!VALID_SCOPES.contains(normalizedScope)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "scope_type must be one of: global, channel, event, radar"
            );
        }
        String normalizedScopeId = "global".equals(normalizedScope) ? null : normalizeBlankToNull(scopeId);
        int clampedLimit = limit <= 0 ? DEFAULT_HISTORY_LIMIT : Math.min(limit, MAX_HISTORY_LIMIT);
        PageRequest pageable = PageRequest.of(0, clampedLimit);

        List<QaLogDocument> logs = normalizedScopeId == null
                ? qaLogRepository.findByUserIdAndScopeTypeOrderByCreatedAtDesc(
                        user.userId(), normalizedScope, pageable)
                : qaLogRepository.findByUserIdAndScopeTypeAndScopeIdOrderByCreatedAtDesc(
                        user.userId(), normalizedScope, normalizedScopeId, pageable);

        return logs.stream()
                .filter(doc -> !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(doc.question(), doc.answer()))
                .map(QaService::toAskResponse)
                .toList();
    }

    private static QaAskResponse toAskResponse(QaLogDocument doc) {
        List<QaKeyPointDto> keyPoints = doc.keyPoints() == null
                ? List.of()
                : doc.keyPoints().stream()
                        .map(kp -> new QaKeyPointDto(kp.text(), kp.citeId()))
                        .toList();
        List<CitationDto> citations = doc.citations() == null
                ? List.of()
                : doc.citations().stream()
                        .map(c -> new CitationDto(
                                c.citeId(),
                                c.articleId(),
                                c.url(),
                                c.sourceName(),
                                c.title(),
                                c.verbatimQuote(),
                                c.eventId()
                        ))
                        .toList();
        QaAskResponse response = new QaAskResponse(
                doc.qaId(),
                doc.scopeType(),
                doc.scopeId(),
                doc.question(),
                doc.answer(),
                keyPoints,
                citations,
                doc.insufficientEvidence(),
                doc.safetyStatus(),
                doc.createdAt()
        );
        return sanitizeQaResponse(enrichEventScopeCitations(response, doc.scopeType(), doc.scopeId()));
    }

    private static QaAskResponse sanitizeQaResponse(QaAskResponse response) {
        if (response == null) {
            return null;
        }
        if (BuiltInSensitiveWordGuard.hasHardBlockSignal(response.answer())) {
            return new QaAskResponse(
                    response.qaId(),
                    response.scopeType(),
                    response.scopeId(),
                    "",
                    "该内容涉及受限信息，暂不展示。",
                    List.of(),
                    List.of(),
                    false,
                    "refused",
                    response.createdAt()
            );
        }
        List<QaKeyPointDto> safeKeyPoints = response.keyPoints() == null
                ? List.of()
                : response.keyPoints().stream()
                        .filter(kp -> kp != null && !BuiltInSensitiveWordGuard.hasHardBlockSignal(kp.text()))
                        .map(kp -> new QaKeyPointDto(
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(kp.text()),
                                kp.citeId()
                        ))
                        .toList();
        List<CitationDto> safeCitations = response.citations() == null
                ? List.of()
                : response.citations().stream()
                        .filter(c -> c != null && !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(c.title(), c.verbatimQuote()))
                        .map(c -> new CitationDto(
                                c.citeId(),
                                c.articleId(),
                                c.url(),
                                c.sourceName(),
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.title()),
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.verbatimQuote()),
                                c.eventId()
                        ))
                        .toList();
        return new QaAskResponse(
                response.qaId(),
                response.scopeType(),
                response.scopeId(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(response.question()),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(response.answer()),
                safeKeyPoints,
                safeCitations,
                response.insufficientEvidence(),
                response.safetyStatus(),
                response.createdAt()
        );
    }

    private static QaAskResponse enrichEventScopeCitations(
            QaAskResponse response,
            String scopeType,
            String scopeId
    ) {
        if (response == null || !"event".equals(scopeType) || scopeId == null || response.citations() == null) {
            return response;
        }
        boolean needsEnrichment = response.citations().stream()
                .anyMatch(c -> c.eventId() == null || c.eventId().isBlank());
        if (!needsEnrichment) {
            return response;
        }
        List<CitationDto> enriched = response.citations().stream()
                .map(c -> (c.eventId() != null && !c.eventId().isBlank())
                        ? c
                        : new CitationDto(
                                c.citeId(),
                                c.articleId(),
                                c.url(),
                                c.sourceName(),
                                c.title(),
                                c.verbatimQuote(),
                                scopeId
                        ))
                .toList();
        return new QaAskResponse(
                response.qaId(),
                response.scopeType(),
                response.scopeId(),
                response.question(),
                response.answer(),
                response.keyPoints(),
                enriched,
                response.insufficientEvidence(),
                response.safetyStatus(),
                response.createdAt()
        );
    }

    private static String normalizeBlankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
