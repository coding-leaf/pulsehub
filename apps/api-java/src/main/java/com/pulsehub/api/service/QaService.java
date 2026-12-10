package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.QaAskRequest;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
    private static final Set<String> VALID_SCOPES = Set.of("global", "channel", "event", "radar");

    private final EventRepository eventRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final RadarWorkspaceService radarWorkspaceService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final QuotaService quotaService;
    private final AiRpcClient aiRpcClient;

    public QaService(
            EventRepository eventRepository,
            RadarRuleRepository radarRuleRepository,
            RadarWorkspaceService radarWorkspaceService,
            SlidingWindowRateLimiter rateLimiter,
            QuotaService quotaService,
            AiRpcClient aiRpcClient
    ) {
        this.eventRepository = eventRepository;
        this.radarRuleRepository = radarRuleRepository;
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
        return enrichEventScopeCitations(response, scopeType, scopeId);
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
