package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.QaAskRequest;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.api.dto.QaCompareRequest;
import com.pulsehub.api.api.dto.QaCompareResponse;
import com.pulsehub.api.api.dto.QaKeyPointDto;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.QaLogDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.SavedEventDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.QaLogRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.SavedEventRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * Orchestrates In-Corpus Cited AI Q&A across global, channel, event, radar, and library scopes.
 * Enforces Fail-Closed pre-checks before rate limiting, quota consumption, and RPC dispatch.
 */
@Service
public class QaService {

    private static final int MIN_QUESTION_LEN = 2;
    private static final int MAX_QUESTION_LEN = 300;
    private static final int MAX_RADAR_CONTEXT_EVENTS = 20;
    private static final int MAX_LIBRARY_CONTEXT_EVENTS = 30;
    private static final int MAX_LIBRARY_SCOPE_ID_LEN = 40;
    private static final String LIBRARY_SCOPE_ALL = "all";
    private static final int DEFAULT_HISTORY_LIMIT = 10;
    private static final int MAX_HISTORY_LIMIT = 20;
    private static final Set<String> VALID_SCOPES = Set.of("global", "channel", "event", "radar", "library");

    private final EventRepository eventRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final QaLogRepository qaLogRepository;
    private final RadarWorkspaceService radarWorkspaceService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final QuotaService quotaService;
    private final AiRpcClient aiRpcClient;
    private final ComplianceLexiconService complianceLexiconService;
    private final EffectivePlanService effectivePlanService;
    private final SavedEventRepository savedEventRepository;

    @Autowired
    public QaService(
            EventRepository eventRepository,
            RadarRuleRepository radarRuleRepository,
            QaLogRepository qaLogRepository,
            RadarWorkspaceService radarWorkspaceService,
            SlidingWindowRateLimiter rateLimiter,
            QuotaService quotaService,
            AiRpcClient aiRpcClient,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider,
            ObjectProvider<EffectivePlanService> effectivePlanServiceProvider,
            ObjectProvider<SavedEventRepository> savedEventRepositoryProvider
    ) {
        this(
                eventRepository,
                radarRuleRepository,
                qaLogRepository,
                radarWorkspaceService,
                rateLimiter,
                quotaService,
                aiRpcClient,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                effectivePlanServiceProvider != null ? effectivePlanServiceProvider.getIfAvailable() : null,
                savedEventRepositoryProvider != null ? savedEventRepositoryProvider.getIfAvailable() : null
        );
    }

    public QaService(
            EventRepository eventRepository,
            RadarRuleRepository radarRuleRepository,
            QaLogRepository qaLogRepository,
            RadarWorkspaceService radarWorkspaceService,
            SlidingWindowRateLimiter rateLimiter,
            QuotaService quotaService,
            AiRpcClient aiRpcClient
    ) {
        this(
                eventRepository,
                radarRuleRepository,
                qaLogRepository,
                radarWorkspaceService,
                rateLimiter,
                quotaService,
                aiRpcClient,
                (ComplianceLexiconService) null,
                (EffectivePlanService) null,
                (SavedEventRepository) null
        );
    }

    public QaService(
            EventRepository eventRepository,
            RadarRuleRepository radarRuleRepository,
            QaLogRepository qaLogRepository,
            RadarWorkspaceService radarWorkspaceService,
            SlidingWindowRateLimiter rateLimiter,
            QuotaService quotaService,
            AiRpcClient aiRpcClient,
            ComplianceLexiconService complianceLexiconService
    ) {
        this(
                eventRepository,
                radarRuleRepository,
                qaLogRepository,
                radarWorkspaceService,
                rateLimiter,
                quotaService,
                aiRpcClient,
                complianceLexiconService,
                null,
                null
        );
    }

    public QaService(
            EventRepository eventRepository,
            RadarRuleRepository radarRuleRepository,
            QaLogRepository qaLogRepository,
            RadarWorkspaceService radarWorkspaceService,
            SlidingWindowRateLimiter rateLimiter,
            QuotaService quotaService,
            AiRpcClient aiRpcClient,
            ComplianceLexiconService complianceLexiconService,
            EffectivePlanService effectivePlanService
    ) {
        this(
                eventRepository,
                radarRuleRepository,
                qaLogRepository,
                radarWorkspaceService,
                rateLimiter,
                quotaService,
                aiRpcClient,
                complianceLexiconService,
                effectivePlanService,
                null
        );
    }

    public QaService(
            EventRepository eventRepository,
            RadarRuleRepository radarRuleRepository,
            QaLogRepository qaLogRepository,
            RadarWorkspaceService radarWorkspaceService,
            SlidingWindowRateLimiter rateLimiter,
            QuotaService quotaService,
            AiRpcClient aiRpcClient,
            ComplianceLexiconService complianceLexiconService,
            EffectivePlanService effectivePlanService,
            SavedEventRepository savedEventRepository
    ) {
        this.eventRepository = eventRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.qaLogRepository = qaLogRepository;
        this.radarWorkspaceService = radarWorkspaceService;
        this.rateLimiter = rateLimiter;
        this.quotaService = quotaService;
        this.aiRpcClient = aiRpcClient;
        this.complianceLexiconService = complianceLexiconService;
        this.effectivePlanService = effectivePlanService;
        this.savedEventRepository = savedEventRepository;
    }

    public QaAskResponse ask(AuthenticatedUser user, QaAskRequest request) {
        String question = request.question() == null ? "" : request.question().trim();
        if (question.length() < MIN_QUESTION_LEN || question.length() > MAX_QUESTION_LEN) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "question must be between 2 and 300 characters"
            );
        }

        DynamicRulesSnapshot rules = dynamicRules();
        if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(question, rules)) {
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

        if (BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(question, rules)) {
            return new QaAskResponse(
                    "qa_refused_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                    request.scopeType() == null ? "global" : request.scopeType().trim().toLowerCase(Locale.ROOT),
                    normalizeBlankToNull(request.scopeId()),
                    "",
                    "PulseHub 仅提供多源客观资讯聚合与分析，不提供个股推荐、买卖建议或目标价预测。",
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
                    "scope_type must be one of: global, channel, event, radar, library"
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
            case "library" -> {
                scopeId = normalizeLibraryScopeId(scopeId);
                if (!LIBRARY_SCOPE_ALL.equals(scopeId)) {
                    if (scopeId.length() > MAX_LIBRARY_SCOPE_ID_LEN) {
                        throw new PulseHubException(
                                ErrorCode.BAD_REQUEST,
                                "scope_id must be at most " + MAX_LIBRARY_SCOPE_ID_LEN + " characters for library scope"
                        );
                    }
                    if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(scopeId, rules)) {
                        return new QaAskResponse(
                                "qa_refused_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                                scopeType,
                                null,
                                "",
                                "该分组名称涉及受限内容，无法基于该范围回答。",
                                List.of(),
                                List.of(),
                                false,
                                "refused",
                                Instant.now()
                        );
                    }
                }
                radarEventIds = resolvePassedLibraryEventIds(user.userId(), scopeId, rules);
                if (radarEventIds.isEmpty()) {
                    return new QaAskResponse(
                            "qa_empty_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                            scopeType,
                            scopeId,
                            BuiltInSensitiveWordGuard.sanitizeLeaderNames(question),
                            "当前情报库暂无可供问答的已审校收藏事件，请先收藏事件后再提问。",
                            List.of(),
                            List.of(),
                            true,
                            SafetyStatus.PASSED.getValue(),
                            Instant.now()
                    );
                }
            }
            default -> throw new PulseHubException(ErrorCode.BAD_REQUEST, "unsupported scope_type");
        }

        List<QaAskRequest.QaTurn> safeHistory = sanitizeAndValidateHistory(request.history(), rules);
        if (safeHistory == null) {
            return new QaAskResponse(
                    "qa_refused_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                    request.scopeType() == null ? "global" : request.scopeType().trim().toLowerCase(Locale.ROOT),
                    normalizeBlankToNull(request.scopeId()),
                    "",
                    "历史对话包含受限内容，无法继续当前上下文。",
                    List.of(),
                    List.of(),
                    false,
                    "refused",
                    Instant.now()
            );
        }

        rateLimiter.checkAllowed(RateLimitPolicies.AI_QA, user.userId());
        String effectivePlanTier = effectivePlanService != null
                ? effectivePlanService.resolvePlanTier(user.userId(), user.planTier())
                : user.planTier();
        quotaService.consume(user.userId(), effectivePlanTier, QuotaMetric.AI_QA);

        QaAskResponse response = aiRpcClient.requestQaAsk(new AiRpcClient.QaAskRpcRequest(
                user.userId(),
                scopeType,
                scopeId,
                question,
                channelKey,
                radarEventIds,
                null,
                safeHistory
        ));
        return sanitizeQaResponse(enrichEventScopeCitations(response, scopeType, scopeId), rules);
    }

    public QaCompareResponse compareEvents(AuthenticatedUser user, QaCompareRequest request) {
        if (request == null || request.eventIds() == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "event_ids is required");
        }
        Set<String> distinctIds = new LinkedHashSet<>();
        for (String id : request.eventIds()) {
            if (id != null && !id.isBlank()) {
                distinctIds.add(id.trim());
            }
        }
        if (distinctIds.size() < 2 || distinctIds.size() > 5) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "请选择 2 至 5 个不同事件进行对比");
        }

        DynamicRulesSnapshot rules = dynamicRules();
        String focus = normalizeBlankToNull(request.focus());
        if (focus != null) {
            if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(focus, rules)) {
                throw new PulseHubException(
                        ErrorCode.CONTENT_MODERATION_BLOCKED,
                        "输入内容「对比维度」包含受限或违规词汇，请修改后重试"
                );
            }
            if (BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(focus, rules)) {
                return new QaCompareResponse(
                        "refused",
                        "refused",
                        "不支持的对比方向",
                        "PulseHub 仅提供多源客观资讯聚合与对比分析，不提供个股推荐、买卖建议或目标价预测。",
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        "guard"
                );
            }
        }

        List<EventDocument> passedEvents = eventRepository
                .findByEventIdInAndSafetyStatus(distinctIds, SafetyStatus.PASSED.getValue())
                .stream()
                .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                .toList();
        if (passedEvents.size() != distinctIds.size()) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND, "部分所选事件不存在或未通过安全校验");
        }
        for (EventDocument event : passedEvents) {
            if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, event.title(), event.summaryLead())) {
                throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND, "部分所选事件暂不可用于对比分析");
            }
        }

        rateLimiter.checkAllowed(RateLimitPolicies.AI_QA, user.userId());
        String effectivePlanTier = effectivePlanService != null
                ? effectivePlanService.resolvePlanTier(user.userId(), user.planTier())
                : user.planTier();
        quotaService.consume(user.userId(), effectivePlanTier, QuotaMetric.AI_QA);

        QaCompareResponse raw = aiRpcClient.requestEventsCompare(new AiRpcClient.EventsCompareRpcRequest(
                user.userId(),
                List.copyOf(distinctIds),
                focus,
                null
        ));
        return sanitizeCompareResponse(raw, rules);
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
                    "scope_type must be one of: global, channel, event, radar, library"
            );
        }
        String normalizedScopeId = switch (normalizedScope) {
            case "global" -> null;
            case "library" -> normalizeLibraryScopeId(scopeId);
            default -> normalizeBlankToNull(scopeId);
        };
        int clampedLimit = limit <= 0 ? DEFAULT_HISTORY_LIMIT : Math.min(limit, MAX_HISTORY_LIMIT);
        PageRequest pageable = PageRequest.of(0, clampedLimit);

        List<QaLogDocument> logs = normalizedScopeId == null
                ? qaLogRepository.findByUserIdAndScopeTypeOrderByCreatedAtDesc(
                        user.userId(), normalizedScope, pageable)
                : qaLogRepository.findByUserIdAndScopeTypeAndScopeIdOrderByCreatedAtDesc(
                        user.userId(), normalizedScope, normalizedScopeId, pageable);

        DynamicRulesSnapshot rules = dynamicRules();
        return logs.stream()
                .filter(doc -> !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, doc.question(), doc.answer()))
                .map(doc -> toAskResponse(doc, rules))
                .toList();
    }

    private static QaAskResponse toAskResponse(QaLogDocument doc, DynamicRulesSnapshot rules) {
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
        return sanitizeQaResponse(enrichEventScopeCitations(response, doc.scopeType(), doc.scopeId()), rules);
    }

    private static QaAskResponse sanitizeQaResponse(QaAskResponse response, DynamicRulesSnapshot rules) {
        if (response == null) {
            return null;
        }
        if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, response.question(), response.answer())) {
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
                        .filter(kp -> kp != null && !BuiltInSensitiveWordGuard.hasHardBlockSignal(kp.text(), rules))
                        .map(kp -> new QaKeyPointDto(
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(kp.text()),
                                kp.citeId()
                        ))
                        .toList();
        List<CitationDto> safeCitations = response.citations() == null
                ? List.of()
                : response.citations().stream()
                        .filter(c -> c != null && !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                                rules, c.sourceName(), c.title(), c.verbatimQuote()))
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

    private static List<QaAskRequest.QaTurn> sanitizeAndValidateHistory(
            List<QaAskRequest.QaTurn> history,
            DynamicRulesSnapshot rules
    ) {
        if (history == null || history.isEmpty()) {
            return List.of();
        }
        int start = Math.max(0, history.size() - 5);
        List<QaAskRequest.QaTurn> sanitized = new ArrayList<>();
        for (int i = start; i < history.size(); i++) {
            QaAskRequest.QaTurn turn = history.get(i);
            if (turn == null) {
                continue;
            }
            String q = turn.question() == null ? "" : turn.question().trim();
            String a = turn.answer() == null ? "" : turn.answer().trim();
            if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, q, a)) {
                return null;
            }
            if (q.isEmpty() && a.isEmpty()) {
                continue;
            }
            if (q.length() > 300) {
                q = q.substring(0, 300);
            }
            if (a.length() > 600) {
                a = a.substring(0, 600);
            }
            sanitized.add(new QaAskRequest.QaTurn(
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(q),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(a)
            ));
        }
        return sanitized;
    }

    private static QaCompareResponse sanitizeCompareResponse(QaCompareResponse response, DynamicRulesSnapshot rules) {
        if (response == null) {
            return null;
        }
        if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, response.title(), response.executiveSummary())
                || BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(response.executiveSummary(), rules)) {
            return new QaCompareResponse(
                    "refused",
                    "refused",
                    "对比结果受限",
                    "该对比结果涉及受限或合规禁用内容，暂不展示。",
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    response.model()
            );
        }
        List<String> commonThreads = response.commonThreads() == null
                ? List.of()
                : response.commonThreads().stream()
                        .filter(s -> s != null && !BuiltInSensitiveWordGuard.hasHardBlockSignal(s, rules))
                        .map(BuiltInSensitiveWordGuard::sanitizeLeaderNames)
                        .toList();
        List<QaCompareResponse.KeyDifference> keyDifferences = response.keyDifferences() == null
                ? List.of()
                : response.keyDifferences().stream()
                        .filter(d -> d != null && !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, d.dimension(), d.summary()))
                        .map(d -> new QaCompareResponse.KeyDifference(
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(d.dimension()),
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(d.summary()),
                                d.citeIds() != null ? d.citeIds() : List.of()
                        ))
                        .toList();
        List<QaCompareResponse.EventMatrixRow> matrix = response.eventMatrix() == null
                ? List.of()
                : response.eventMatrix().stream()
                        .filter(m -> m != null && !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, m.title(), m.coreTakeaway()))
                        .map(m -> new QaCompareResponse.EventMatrixRow(
                                m.eventId(),
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(m.title()),
                                m.channelKey(),
                                m.heatScore(),
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(m.coreTakeaway())
                        ))
                        .toList();
        List<CitationDto> citations = response.citations() == null
                ? List.of()
                : response.citations().stream()
                        .filter(c -> c != null && !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                                rules, c.sourceName(), c.title(), c.verbatimQuote()))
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
        return new QaCompareResponse(
                response.status(),
                response.safetyStatus(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(response.title()),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(response.executiveSummary()),
                commonThreads,
                keyDifferences,
                matrix,
                citations,
                response.model()
        );
    }

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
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

    private List<String> resolvePassedLibraryEventIds(
            String userId,
            String scopeId,
            DynamicRulesSnapshot rules
    ) {
        if (savedEventRepository == null) {
            return List.of();
        }
        List<SavedEventDocument> savedDocs =
                savedEventRepository.findByUserIdOrderByPinnedDescUpdatedAtDesc(userId);
        if (savedDocs == null || savedDocs.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> candidateIds = new LinkedHashSet<>();
        for (SavedEventDocument doc : savedDocs) {
            if (doc == null || doc.eventId() == null || doc.eventId().isBlank()) {
                continue;
            }
            String resolvedFolder = (doc.folder() == null || doc.folder().isBlank())
                    ? SavedEventDocument.DEFAULT_FOLDER
                    : doc.folder().trim();
            if (!LIBRARY_SCOPE_ALL.equals(scopeId) && !scopeId.equals(resolvedFolder)) {
                continue;
            }
            candidateIds.add(doc.eventId().trim());
        }
        if (candidateIds.isEmpty()) {
            return List.of();
        }
        List<EventDocument> passedDocs = eventRepository.findByEventIdInAndSafetyStatus(
                candidateIds,
                SafetyStatus.PASSED.getValue()
        );
        if (passedDocs == null || passedDocs.isEmpty()) {
            return List.of();
        }
        Set<String> verifiedPassedIds = new LinkedHashSet<>();
        for (EventDocument event : passedDocs) {
            if (event == null || event.eventId() == null || event.eventId().isBlank()) {
                continue;
            }
            if (!SafetyStatus.isPassed(event.safetyStatus())) {
                continue;
            }
            if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, event.title(), event.summaryLead())) {
                continue;
            }
            verifiedPassedIds.add(event.eventId().trim());
        }
        List<String> ordered = new ArrayList<>(Math.min(candidateIds.size(), MAX_LIBRARY_CONTEXT_EVENTS));
        for (String id : candidateIds) {
            if (verifiedPassedIds.contains(id)) {
                ordered.add(id);
                if (ordered.size() >= MAX_LIBRARY_CONTEXT_EVENTS) {
                    break;
                }
            }
        }
        return List.copyOf(ordered);
    }

    private static String normalizeLibraryScopeId(String value) {
        String trimmed = normalizeBlankToNull(value);
        if (trimmed == null || LIBRARY_SCOPE_ALL.equalsIgnoreCase(trimmed)) {
            return LIBRARY_SCOPE_ALL;
        }
        return trimmed;
    }

    private static String normalizeBlankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
