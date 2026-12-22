package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AdminAiBillingResponse;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigPayload;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigUpdateRequest;
import com.pulsehub.api.api.dto.AdminAiBudgetPayload;
import com.pulsehub.api.api.dto.AdminAiEmergencyStopRequest;
import com.pulsehub.api.api.dto.AdminAuditLogPageResponse;
import com.pulsehub.api.api.dto.AdminChannelCreateRequest;
import com.pulsehub.api.api.dto.AdminChannelItem;
import com.pulsehub.api.api.dto.AdminChannelPatchRequest;
import com.pulsehub.api.api.dto.AdminCrawlTriggerRequest;
import com.pulsehub.api.api.dto.AdminDlqBatchDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqBatchReplayPayload;
import com.pulsehub.api.api.dto.AdminDlqBatchRequest;
import com.pulsehub.api.api.dto.AdminDlqDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqListPayload;
import com.pulsehub.api.api.dto.AdminDlqReplayPayload;
import com.pulsehub.api.api.dto.AdminEventBlockPayload;
import com.pulsehub.api.api.dto.AdminEventBlockRequest;
import com.pulsehub.api.api.dto.AdminHydrateShortArticlesRequest;
import com.pulsehub.api.api.dto.AdminOpsAlertConfigPayload;
import com.pulsehub.api.api.dto.AdminOpsAlertConfigUpdateRequest;
import com.pulsehub.api.api.dto.AdminOpsAlertTestPayload;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminOverviewResponse;
import com.pulsehub.api.api.dto.AdminPipelineRunItem;
import com.pulsehub.api.api.dto.AdminSafetyStatsPayload;
import com.pulsehub.api.api.dto.AdminSourceCreateRequest;
import com.pulsehub.api.api.dto.AdminSourceDeletePayload;
import com.pulsehub.api.api.dto.AdminSourceItem;
import com.pulsehub.api.api.dto.AdminSourcePatchRequest;
import com.pulsehub.api.api.dto.AdminSourceTestPayload;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload;
import com.pulsehub.api.api.dto.AdminTrendsRefreshRequest;
import com.pulsehub.api.api.dto.AdminUserItem;
import com.pulsehub.api.api.dto.AdminUserPageResponse;
import com.pulsehub.api.api.dto.AdminUserPatchRequest;
import com.pulsehub.api.api.dto.AdminUserRevokeSessionsPayload;
import com.pulsehub.api.api.dto.AdminUserRevokeSessionsRequest;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AdminAiBillingService;
import com.pulsehub.api.service.AdminAuditLogService;
import com.pulsehub.api.service.AdminGovernanceService;
import com.pulsehub.api.service.AdminOpsAlertService;
import com.pulsehub.api.service.AdminOpsService;
import com.pulsehub.api.service.AdminOverviewService;
import com.pulsehub.api.service.AdminSourceChannelService;
import com.pulsehub.api.service.AdminSystemHealthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin-only operations, governance, audit & observability endpoints protected by RBAC {@code role == "admin"}.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequireAuth(roles = {"admin"})
public class AdminController {

    private final AdminOverviewService adminOverviewService;
    private final AdminOpsService adminOpsService;
    private final AdminAiBillingService adminAiBillingService;
    private final AdminGovernanceService adminGovernanceService;
    private final AdminAuditLogService adminAuditLogService;
    private final AdminSystemHealthService adminSystemHealthService;
    private final AdminOpsAlertService adminOpsAlertService;
    private final AdminSourceChannelService adminSourceChannelService;

    public AdminController(AdminOverviewService adminOverviewService) {
        this(adminOverviewService, null, null, null, null, null, null, null);
    }

    public AdminController(
            AdminOverviewService adminOverviewService,
            ObjectProvider<AdminOpsService> adminOpsServiceProvider
    ) {
        this(adminOverviewService, adminOpsServiceProvider, null, null, null, null, null, null);
    }

    public AdminController(
            AdminOverviewService adminOverviewService,
            ObjectProvider<AdminOpsService> adminOpsServiceProvider,
            ObjectProvider<AdminAiBillingService> adminAiBillingServiceProvider
    ) {
        this(adminOverviewService, adminOpsServiceProvider, adminAiBillingServiceProvider, null, null, null, null, null);
    }

    public AdminController(
            AdminOverviewService adminOverviewService,
            ObjectProvider<AdminOpsService> adminOpsServiceProvider,
            ObjectProvider<AdminAiBillingService> adminAiBillingServiceProvider,
            ObjectProvider<AdminGovernanceService> adminGovernanceServiceProvider,
            ObjectProvider<AdminAuditLogService> adminAuditLogServiceProvider
    ) {
        this(
                adminOverviewService,
                adminOpsServiceProvider,
                adminAiBillingServiceProvider,
                adminGovernanceServiceProvider,
                adminAuditLogServiceProvider,
                null,
                null,
                null
        );
    }

    @Autowired
    public AdminController(
            AdminOverviewService adminOverviewService,
            ObjectProvider<AdminOpsService> adminOpsServiceProvider,
            ObjectProvider<AdminAiBillingService> adminAiBillingServiceProvider,
            ObjectProvider<AdminGovernanceService> adminGovernanceServiceProvider,
            ObjectProvider<AdminAuditLogService> adminAuditLogServiceProvider,
            ObjectProvider<AdminSystemHealthService> adminSystemHealthServiceProvider,
            ObjectProvider<AdminOpsAlertService> adminOpsAlertServiceProvider,
            ObjectProvider<AdminSourceChannelService> adminSourceChannelServiceProvider
    ) {
        this.adminOverviewService = adminOverviewService;
        this.adminOpsService = adminOpsServiceProvider != null ? adminOpsServiceProvider.getIfAvailable() : null;
        this.adminAiBillingService = adminAiBillingServiceProvider != null
                ? adminAiBillingServiceProvider.getIfAvailable()
                : null;
        this.adminGovernanceService = adminGovernanceServiceProvider != null
                ? adminGovernanceServiceProvider.getIfAvailable()
                : null;
        this.adminAuditLogService = adminAuditLogServiceProvider != null
                ? adminAuditLogServiceProvider.getIfAvailable()
                : null;
        this.adminSystemHealthService = adminSystemHealthServiceProvider != null
                ? adminSystemHealthServiceProvider.getIfAvailable()
                : null;
        this.adminOpsAlertService = adminOpsAlertServiceProvider != null
                ? adminOpsAlertServiceProvider.getIfAvailable()
                : null;
        this.adminSourceChannelService = adminSourceChannelServiceProvider != null
                ? adminSourceChannelServiceProvider.getIfAvailable()
                : null;
    }

    @GetMapping("/overview")
    public ApiResponse<AdminOverviewResponse> getOverview() {
        return ApiResponse.ok(adminOverviewService.getOverview());
    }

    @GetMapping("/sources")
    public ApiResponse<List<AdminSourceItem>> listSources() {
        return ApiResponse.ok(adminOpsService.listSources());
    }

    @PostMapping("/sources")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AdminSourceItem> createSource(
            @Valid @RequestBody AdminSourceCreateRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(adminSourceChannelService.createSource(request, admin, AuthContext.clientIp(httpRequest)));
    }

    @PatchMapping("/sources/{sourceId}")
    public ApiResponse<AdminSourceItem> updateSourceEnabled(
            @PathVariable("sourceId") String sourceId,
            @Valid @RequestBody AdminSourcePatchRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        if (request.isToggleOnly()) {
            AdminSourceItem result = adminOpsService.updateSourceEnabled(sourceId, request.enabled());
            recordAudit(
                    admin,
                    httpRequest,
                    "source.toggle",
                    "source",
                    sourceId,
                    null,
                    null,
                    Map.of("enabled", result.enabled())
            );
            return ApiResponse.ok(result);
        }
        return ApiResponse.ok(adminSourceChannelService.updateSource(
                sourceId,
                request,
                admin,
                AuthContext.clientIp(httpRequest)
        ));
    }

    @DeleteMapping("/sources/{sourceId}")
    public ApiResponse<AdminSourceDeletePayload> deleteSource(
            @PathVariable("sourceId") String sourceId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(adminSourceChannelService.deleteSource(sourceId, admin, AuthContext.clientIp(httpRequest)));
    }

    @PostMapping("/sources/{sourceId}/test")
    public ApiResponse<AdminSourceTestPayload> testSource(
            @PathVariable("sourceId") String sourceId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(adminSourceChannelService.testSource(sourceId, admin, AuthContext.clientIp(httpRequest)));
    }

    @GetMapping("/channels")
    public ApiResponse<List<AdminChannelItem>> listChannels() {
        return ApiResponse.ok(adminSourceChannelService.listChannels());
    }

    @PostMapping("/channels")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AdminChannelItem> createChannel(
            @Valid @RequestBody AdminChannelCreateRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(adminSourceChannelService.createChannel(request, admin, AuthContext.clientIp(httpRequest)));
    }

    @PatchMapping("/channels/{channelKey}")
    public ApiResponse<AdminChannelItem> updateChannel(
            @PathVariable("channelKey") String channelKey,
            @Valid @RequestBody AdminChannelPatchRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(adminSourceChannelService.updateChannel(
                channelKey,
                request,
                admin,
                AuthContext.clientIp(httpRequest)
        ));
    }

    @PostMapping("/sources/{sourceId}/reset-circuit")
    public ApiResponse<AdminOpsCommandPayload> resetSourceCircuit(
            @PathVariable("sourceId") String sourceId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        AdminOpsCommandPayload result = adminOpsService.resetSourceCircuit(sourceId, admin.userId());
        recordAudit(
                admin,
                httpRequest,
                "source.reset_circuit",
                "source",
                sourceId,
                null,
                null,
                Map.of("command_id", result.commandId(), "accepted", result.accepted())
        );
        return ApiResponse.ok(result);
    }

    @GetMapping("/pipeline-runs")
    public ApiResponse<List<AdminPipelineRunItem>> listPipelineRuns(
            @RequestParam(name = "limit", defaultValue = "20") int limit
    ) {
        return ApiResponse.ok(adminOpsService.listPipelineRuns(limit));
    }

    @PostMapping("/ops/crawl")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<AdminOpsCommandPayload> triggerCrawl(
            @RequestBody(required = false) AdminCrawlTriggerRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        String sourceId = request != null ? request.sourceId() : null;
        AdminOpsCommandPayload result = adminOpsService.triggerCrawl(sourceId, admin.userId());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("command_id", result.commandId());
        after.put("source_id", result.sourceId());
        after.put("accepted", result.accepted());
        recordAudit(
                admin,
                httpRequest,
                "ops.crawl",
                "ops",
                (sourceId != null && !sourceId.isBlank()) ? sourceId.trim() : "all",
                null,
                null,
                after
        );
        return ApiResponse.ok(result);
    }

    @GetMapping("/safety-stats")
    public ApiResponse<AdminSafetyStatsPayload> getSafetyStats(
            @RequestParam(name = "days", defaultValue = "7") int days
    ) {
        return ApiResponse.ok(adminOpsService.getSafetyStats(days));
    }

    @GetMapping("/dlq")
    public ApiResponse<AdminDlqListPayload> listDlq(
            @RequestParam(name = "limit", defaultValue = "30") int limit
    ) {
        return ApiResponse.ok(adminOpsService.listDlq(limit));
    }

    @PostMapping("/dlq/{entryId}/replay")
    public ApiResponse<AdminDlqReplayPayload> replayDlqEntry(
            @PathVariable("entryId") String entryId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        AdminDlqReplayPayload result = adminOpsService.replayDlqEntry(entryId);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("origin_stream", result.originStream());
        after.put("replayed_entry_id", result.replayedEntryId());
        after.put("replayed", result.replayed());
        recordAudit(admin, httpRequest, "dlq.replay", "dlq", entryId, null, null, after);
        return ApiResponse.ok(result);
    }

    @PostMapping("/ai-budget/reset-circuit")
    public ApiResponse<AdminAiBudgetPayload> resetAiBudgetCircuit(HttpServletRequest httpRequest) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        AdminAiBudgetPayload result = adminOpsService.resetAiBudgetCircuit();
        recordAudit(
                admin,
                httpRequest,
                "ai_budget.reset_circuit",
                "ai_budget",
                result.day() != null ? result.day() : "today",
                null,
                null,
                Map.of("circuit_open", result.circuitOpen())
        );
        return ApiResponse.ok(result);
    }

    @GetMapping("/ai-budget/billing")
    public ApiResponse<AdminAiBillingResponse> getAiBilling(
            @RequestParam(name = "days", defaultValue = "7") int days
    ) {
        return ApiResponse.ok(adminAiBillingService.getBilling(days));
    }

    @PutMapping("/ai-budget/config")
    public ApiResponse<AdminAiBudgetConfigPayload> updateAiBudgetConfig(
            @Valid @RequestBody AdminAiBudgetConfigUpdateRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        AdminAiBudgetConfigPayload result = adminAiBillingService.updateConfig(admin, request);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("daily_budget_usd", result.dailyBudgetUsd());
        after.put("daily_token_limit", result.dailyTokenLimit());
        after.put("prompt_usd_per_1m", result.promptUsdPer1m());
        after.put("completion_usd_per_1m", result.completionUsdPer1m());
        after.put("usd_to_cny_rate", result.usdToCnyRate());
        recordAudit(admin, httpRequest, "ai_budget.config", "ai_budget", "global", null, null, after);
        return ApiResponse.ok(result);
    }

    @PostMapping("/ai-budget/emergency-stop")
    public ApiResponse<AdminAiBudgetConfigPayload> setAiEmergencyStop(
            @Valid @RequestBody AdminAiEmergencyStopRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        AdminAiBudgetConfigPayload result = adminAiBillingService.setEmergencyStop(admin, request);
        recordAudit(
                admin,
                httpRequest,
                "ai_budget.emergency_stop",
                "ai_budget",
                "global",
                request.reason(),
                null,
                Map.of("emergency_stop", result.emergencyStop())
        );
        return ApiResponse.ok(result);
    }

    @PostMapping("/events/{eventId}/block")
    public ApiResponse<AdminEventBlockPayload> blockEvent(
            @PathVariable("eventId") String eventId,
            @Valid @RequestBody(required = false) AdminEventBlockRequest request,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        AdminGovernanceService.AdminActor actor = new AdminGovernanceService.AdminActor(
                admin,
                AuthContext.clientIp(httpRequest),
                traceId
        );
        return ApiResponse.ok(adminGovernanceService.blockEvent(eventId, request, actor));
    }

    @GetMapping("/users")
    public ApiResponse<AdminUserPageResponse> listUsers(
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "role", required = false) String role,
            @RequestParam(name = "plan_tier", required = false) String planTier,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "20") int pageSize
    ) {
        AdminGovernanceService.AdminUserQuery query = new AdminGovernanceService.AdminUserQuery(
                q,
                status,
                role,
                planTier,
                page,
                pageSize
        );
        return ApiResponse.ok(adminGovernanceService.listUsers(query));
    }

    @PatchMapping("/users/{userId}")
    public ApiResponse<AdminUserItem> updateUser(
            @PathVariable("userId") String userId,
            @Valid @RequestBody AdminUserPatchRequest request,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        AdminGovernanceService.AdminActor actor = new AdminGovernanceService.AdminActor(
                admin,
                AuthContext.clientIp(httpRequest),
                traceId
        );
        return ApiResponse.ok(adminGovernanceService.updateUser(userId, request, actor));
    }

    @PostMapping("/users/{userId}/revoke-sessions")
    public ApiResponse<AdminUserRevokeSessionsPayload> revokeUserSessions(
            @PathVariable("userId") String userId,
            @Valid @RequestBody(required = false) AdminUserRevokeSessionsRequest request,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        AdminGovernanceService.AdminActor actor = new AdminGovernanceService.AdminActor(
                admin,
                AuthContext.clientIp(httpRequest),
                traceId
        );
        return ApiResponse.ok(adminGovernanceService.revokeUserSessions(userId, request, actor));
    }

    @GetMapping("/audit-logs")
    public ApiResponse<AdminAuditLogPageResponse> listAuditLogs(
            @RequestParam(name = "action", required = false) String action,
            @RequestParam(name = "actor_user_id", required = false) String actorUserId,
            @RequestParam(name = "target_type", required = false) String targetType,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "20") int pageSize
    ) {
        AdminAuditLogService.AdminAuditLogQuery query = new AdminAuditLogService.AdminAuditLogQuery(
                action,
                actorUserId,
                targetType,
                page,
                pageSize
        );
        return ApiResponse.ok(adminAuditLogService.listAuditLogs(query));
    }

    @GetMapping("/system-health")
    public ApiResponse<AdminSystemHealthPayload> getSystemHealth() {
        return ApiResponse.ok(adminSystemHealthService.getSystemHealth());
    }

    @GetMapping("/ops/alerts/config")
    public ApiResponse<AdminOpsAlertConfigPayload> getOpsAlertConfig() {
        return ApiResponse.ok(adminOpsAlertService.getConfig());
    }

    @PutMapping("/ops/alerts/config")
    public ApiResponse<AdminOpsAlertConfigPayload> updateOpsAlertConfig(
            @Valid @RequestBody AdminOpsAlertConfigUpdateRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(adminOpsAlertService.updateConfig(request, admin, AuthContext.clientIp(httpRequest)));
    }

    @PostMapping("/ops/alerts/test")
    public ApiResponse<AdminOpsAlertTestPayload> testOpsAlert(HttpServletRequest httpRequest) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(adminOpsAlertService.sendTestAlert(admin, AuthContext.clientIp(httpRequest)));
    }

    @PostMapping("/ops/refresh-trends")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<AdminOpsCommandPayload> refreshTrends(
            @Valid @RequestBody(required = false) AdminTrendsRefreshRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        int days = (request != null && request.days() != null) ? request.days() : 7;
        AdminOpsCommandPayload result = adminOpsService.triggerTrendsRefresh(days, admin.userId());
        recordAudit(
                admin,
                httpRequest,
                "ops.trends_refresh",
                "ops",
                "trends",
                null,
                null,
                Map.of("command_id", result.commandId(), "days", days, "accepted", result.accepted())
        );
        return ApiResponse.ok(result);
    }

    @PostMapping("/ops/hydrate-short-articles")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<AdminOpsCommandPayload> hydrateShortArticles(
            @Valid @RequestBody(required = false) AdminHydrateShortArticlesRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        int limit = (request != null && request.limit() != null) ? request.limit() : 50;
        String sourceId = request != null ? request.sourceId() : null;
        AdminOpsCommandPayload result = adminOpsService.triggerHydrateShortArticles(limit, sourceId, admin.userId());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("command_id", result.commandId());
        after.put("limit", limit);
        after.put("source_id", result.sourceId());
        after.put("accepted", result.accepted());
        recordAudit(
                admin,
                httpRequest,
                "ops.hydrate_short_articles",
                "ops",
                (sourceId != null && !sourceId.isBlank()) ? sourceId.trim() : "all",
                null,
                null,
                after
        );
        return ApiResponse.ok(result);
    }

    @DeleteMapping("/dlq/{entryId}")
    public ApiResponse<AdminDlqDeletePayload> deleteDlqEntry(
            @PathVariable("entryId") String entryId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        AdminDlqDeletePayload result = adminOpsService.deleteDlqEntry(entryId);
        recordAudit(
                admin,
                httpRequest,
                "dlq.delete",
                "dlq",
                entryId,
                null,
                null,
                Map.of("deleted", result.deleted())
        );
        return ApiResponse.ok(result);
    }

    @PostMapping("/dlq/batch-replay")
    public ApiResponse<AdminDlqBatchReplayPayload> batchReplayDlq(
            @Valid @RequestBody AdminDlqBatchRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        AdminDlqBatchReplayPayload result = adminOpsService.batchReplayDlq(request.entryIds());
        recordAudit(
                admin,
                httpRequest,
                "dlq.batch_replay",
                "dlq",
                "batch:" + result.requested(),
                null,
                null,
                Map.of("requested", result.requested(), "succeeded", result.succeeded(), "failed", result.failed())
        );
        return ApiResponse.ok(result);
    }

    @PostMapping("/dlq/batch-delete")
    public ApiResponse<AdminDlqBatchDeletePayload> batchDeleteDlq(
            @Valid @RequestBody AdminDlqBatchRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        AdminDlqBatchDeletePayload result = adminOpsService.batchDeleteDlq(request.entryIds());
        recordAudit(
                admin,
                httpRequest,
                "dlq.batch_delete",
                "dlq",
                "batch:" + result.requested(),
                null,
                null,
                Map.of("requested", result.requested(), "deleted", result.deleted())
        );
        return ApiResponse.ok(result);
    }

    private void recordAudit(
            AuthenticatedUser admin,
            HttpServletRequest httpRequest,
            String action,
            String targetType,
            String targetId,
            String reason,
            Map<String, Object> before,
            Map<String, Object> after
    ) {
        if (adminAuditLogService == null) {
            return;
        }
        adminAuditLogService.record(new AdminAuditLogService.AuditEntryInput(
                admin,
                AuthContext.clientIp(httpRequest),
                action,
                targetType,
                targetId,
                reason,
                before,
                after
        ));
    }
}
