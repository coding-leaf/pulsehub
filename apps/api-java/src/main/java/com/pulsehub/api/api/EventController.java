package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.CohesionDtos.CohesionCheckRequest;
import com.pulsehub.api.api.dto.CohesionDtos.CohesionCheckResponse;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.EventPageResponse;
import com.pulsehub.api.api.dto.EventQuery;
import com.pulsehub.api.api.dto.RelatedEventsResponse;
import com.pulsehub.api.api.dto.SummaryRequestResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.EffectivePlanService;
import com.pulsehub.api.service.EventCohesionService;
import com.pulsehub.api.service.EventQueryService;
import com.pulsehub.api.service.EventSummaryCommandService;
import com.pulsehub.api.service.MarkdownBriefRenderer;
import com.pulsehub.api.service.RelatedEventService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public plaza REST endpoints for event listing, detail, on-demand synthesis, and Markdown export.
 */
@RestController
@RequestMapping("/api/v1/events")
public class EventController {

    private static final MediaType TEXT_MARKDOWN_UTF8 = new MediaType("text", "markdown", StandardCharsets.UTF_8);

    private final EventQueryService eventQueryService;
    private final EventSummaryCommandService summaryCommandService;
    private final MarkdownBriefRenderer markdownBriefRenderer;
    private final QuotaService quotaService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final RelatedEventService relatedEventService;
    private final EffectivePlanService effectivePlanService;
    private final EventCohesionService eventCohesionService;

    @Autowired
    public EventController(
            EventQueryService eventQueryService,
            EventSummaryCommandService summaryCommandService,
            MarkdownBriefRenderer markdownBriefRenderer,
            ObjectProvider<QuotaService> quotaServiceProvider,
            ObjectProvider<SlidingWindowRateLimiter> rateLimiterProvider,
            ObjectProvider<RelatedEventService> relatedEventServiceProvider,
            ObjectProvider<EffectivePlanService> effectivePlanServiceProvider,
            ObjectProvider<EventCohesionService> eventCohesionServiceProvider
    ) {
        this.eventQueryService = eventQueryService;
        this.summaryCommandService = summaryCommandService;
        this.markdownBriefRenderer = markdownBriefRenderer;
        this.quotaService = quotaServiceProvider != null ? quotaServiceProvider.getIfAvailable() : null;
        this.rateLimiter = rateLimiterProvider != null ? rateLimiterProvider.getIfAvailable() : null;
        this.relatedEventService = relatedEventServiceProvider != null ? relatedEventServiceProvider.getIfAvailable() : null;
        this.effectivePlanService = effectivePlanServiceProvider != null ? effectivePlanServiceProvider.getIfAvailable() : null;
        this.eventCohesionService = eventCohesionServiceProvider != null ? eventCohesionServiceProvider.getIfAvailable() : null;
    }

    @GetMapping
    public ApiResponse<EventPageResponse> listEvents(
            @RequestParam(name = "channel_key", required = false) String channelKey,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "sort", required = false) String sort,
            @RequestParam(name = "search_mode", defaultValue = "hybrid") String searchMode,
            @RequestParam(name = "time_range", defaultValue = "all") String timeRange,
            @RequestParam(name = "region", defaultValue = "all") String region,
            @RequestParam(name = "source", required = false) String source,
            @RequestParam(name = "summary_status", defaultValue = "all") String summaryStatus,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "20") int pageSize,
            HttpServletRequest httpRequest
    ) {
        if (q != null && !q.isBlank() && rateLimiter != null) {
            rateLimiter.checkAllowed(RateLimitPolicies.PUBLIC_EVENT_SEARCH, AuthContext.clientIp(httpRequest));
        }
        EventQuery query = new EventQuery(
                channelKey, q, sort, page, pageSize,
                searchMode, timeRange, region, source, summaryStatus
        );
        return ApiResponse.ok(eventQueryService.listEvents(query));
    }

    @PostMapping("/cohesion-check")
    @RequireAuth
    public ApiResponse<CohesionCheckResponse> checkCohesion(
            @Valid @RequestBody CohesionCheckRequest request
    ) {
        if (eventCohesionService == null) {
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "cohesion service unavailable");
        }
        return ApiResponse.ok(eventCohesionService.checkCohesion(request));
    }

    @GetMapping("/{eventId}")
    public ApiResponse<EventDetailResponse> getEventDetail(@PathVariable("eventId") String eventId) {
        return ApiResponse.ok(eventQueryService.getEventDetail(eventId));
    }

    @GetMapping("/{eventId}/related")
    public ApiResponse<RelatedEventsResponse> getRelatedEvents(
            @PathVariable("eventId") String eventId,
            @RequestParam(name = "limit", defaultValue = "6") int limit
    ) {
        if (relatedEventService == null) {
            return ApiResponse.ok(new RelatedEventsResponse(java.util.List.of()));
        }
        return ApiResponse.ok(relatedEventService.findRelatedEvents(eventId, limit));
    }

    @PostMapping("/{clusterId}/summarize")
    @RequireAuth
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<SummaryRequestResponse> requestSummary(
            @PathVariable("clusterId") String clusterId,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            @CurrentUser AuthenticatedUser user
    ) {
        if (rateLimiter != null) {
            rateLimiter.checkAllowed(RateLimitPolicies.EVENT_SUMMARIZE, user.userId());
        }
        return ApiResponse.ok(summaryCommandService.requestSummary(clusterId, traceId));
    }

    @GetMapping(value = "/{eventId}/export.md", produces = "text/markdown; charset=UTF-8")
    public ResponseEntity<String> exportMarkdown(
            @PathVariable("eventId") String eventId,
            HttpServletRequest httpRequest
    ) {
        EventDetailResponse detail = eventQueryService.getEventDetail(eventId);
        Optional<AuthenticatedUser> currentUser = AuthContext.currentUser(httpRequest);
        if (currentUser.isPresent()) {
            if (quotaService != null) {
                AuthenticatedUser user = currentUser.get();
                String effectivePlanTier = effectivePlanService != null
                        ? effectivePlanService.resolvePlanTier(user.userId(), user.planTier())
                        : user.planTier();
                quotaService.consume(user.userId(), effectivePlanTier, QuotaMetric.EXPORTS);
            }
        } else if (rateLimiter != null) {
            rateLimiter.checkAllowed(RateLimitPolicies.ANONYMOUS_EXPORT, AuthContext.clientIp(httpRequest));
        }

        String markdown = markdownBriefRenderer.render(detail);
        String safeFileId = eventId.replaceAll("[^a-zA-Z0-9._-]", "_");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(TEXT_MARKDOWN_UTF8);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("pulsehub-" + safeFileId + ".md", StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok()
                .headers(headers)
                .body(markdown);
    }
}
