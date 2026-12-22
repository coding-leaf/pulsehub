package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AdminCrawlTriggerRequest;
import com.pulsehub.api.api.dto.AdminDlqBatchDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqBatchReplayPayload;
import com.pulsehub.api.api.dto.AdminDlqBatchRequest;
import com.pulsehub.api.api.dto.AdminDlqDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqListPayload;
import com.pulsehub.api.api.dto.AdminDlqReplayPayload;
import com.pulsehub.api.api.dto.AdminHydrateShortArticlesRequest;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminPipelineRunItem;
import com.pulsehub.api.api.dto.AdminSafetyStatsPayload;
import com.pulsehub.api.api.dto.AdminTrendsRefreshRequest;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AdminAuditLogService;
import com.pulsehub.api.service.AdminOpsService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin pipeline operations, safety statistics, and DLQ endpoints protected by RBAC {@code role == "admin"}.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequireAuth(roles = {"admin"})
public class AdminOpsController {

    private final AdminOpsService adminOpsService;
    private final AdminAuditLogService adminAuditLogService;

    public AdminOpsController(
            AdminOpsService adminOpsService,
            ObjectProvider<AdminAuditLogService> adminAuditLogServiceProvider
    ) {
        this.adminOpsService = adminOpsService;
        this.adminAuditLogService = adminAuditLogServiceProvider != null
                ? adminAuditLogServiceProvider.getIfAvailable()
                : null;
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
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        String sourceId = request != null ? request.sourceId() : null;
        AdminOpsCommandPayload result = adminOpsService.triggerCrawl(sourceId, admin.userId());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("command_id", result.commandId());
        after.put("source_id", result.sourceId());
        after.put("accepted", result.accepted());
        recordAudit(
                admin, httpRequest, "ops.crawl", "ops",
                (sourceId != null && !sourceId.isBlank()) ? sourceId.trim() : "all", after
        );
        return ApiResponse.ok(result);
    }

    @PostMapping("/ops/refresh-trends")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<AdminOpsCommandPayload> refreshTrends(
            @Valid @RequestBody(required = false) AdminTrendsRefreshRequest request,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        int days = (request != null && request.days() != null) ? request.days() : 7;
        AdminOpsCommandPayload result = adminOpsService.triggerTrendsRefresh(days, admin.userId());
        recordAudit(
                admin, httpRequest, "ops.trends_refresh", "ops", "trends",
                Map.of("command_id", result.commandId(), "days", days, "accepted", result.accepted())
        );
        return ApiResponse.ok(result);
    }

    @PostMapping("/ops/hydrate-short-articles")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<AdminOpsCommandPayload> hydrateShortArticles(
            @Valid @RequestBody(required = false) AdminHydrateShortArticlesRequest request,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        int limit = (request != null && request.limit() != null) ? request.limit() : 50;
        String sourceId = request != null ? request.sourceId() : null;
        AdminOpsCommandPayload result = adminOpsService.triggerHydrateShortArticles(limit, sourceId, admin.userId());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("command_id", result.commandId());
        after.put("limit", limit);
        after.put("source_id", result.sourceId());
        after.put("accepted", result.accepted());
        recordAudit(
                admin, httpRequest, "ops.hydrate_short_articles", "ops",
                (sourceId != null && !sourceId.isBlank()) ? sourceId.trim() : "all", after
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
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminDlqReplayPayload result = adminOpsService.replayDlqEntry(entryId);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("origin_stream", result.originStream());
        after.put("replayed_entry_id", result.replayedEntryId());
        after.put("replayed", result.replayed());
        recordAudit(admin, httpRequest, "dlq.replay", "dlq", entryId, after);
        return ApiResponse.ok(result);
    }

    @DeleteMapping("/dlq/{entryId}")
    public ApiResponse<AdminDlqDeletePayload> deleteDlqEntry(
            @PathVariable("entryId") String entryId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminDlqDeletePayload result = adminOpsService.deleteDlqEntry(entryId);
        recordAudit(admin, httpRequest, "dlq.delete", "dlq", entryId, Map.of("deleted", result.deleted()));
        return ApiResponse.ok(result);
    }

    @PostMapping("/dlq/batch-replay")
    public ApiResponse<AdminDlqBatchReplayPayload> batchReplayDlq(
            @Valid @RequestBody AdminDlqBatchRequest request,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminDlqBatchReplayPayload result = adminOpsService.batchReplayDlq(request.entryIds());
        recordAudit(
                admin, httpRequest, "dlq.batch_replay", "dlq", "batch:" + result.requested(),
                Map.of("requested", result.requested(), "succeeded", result.succeeded(), "failed", result.failed())
        );
        return ApiResponse.ok(result);
    }

    @PostMapping("/dlq/batch-delete")
    public ApiResponse<AdminDlqBatchDeletePayload> batchDeleteDlq(
            @Valid @RequestBody AdminDlqBatchRequest request,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminDlqBatchDeletePayload result = adminOpsService.batchDeleteDlq(request.entryIds());
        recordAudit(
                admin, httpRequest, "dlq.batch_delete", "dlq", "batch:" + result.requested(),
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
            Map<String, Object> after
    ) {
        if (adminAuditLogService == null) {
            return;
        }
        adminAuditLogService.record(new AdminAuditLogService.AuditEntryInput(
                admin, AuthContext.clientIp(httpRequest), action, targetType, targetId, null, null, after
        ));
    }
}
