package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AdminAiBillingResponse;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigPayload;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigUpdateRequest;
import com.pulsehub.api.api.dto.AdminAiBudgetPayload;
import com.pulsehub.api.api.dto.AdminAiEmergencyStopRequest;
import com.pulsehub.api.api.dto.AdminCrawlTriggerRequest;
import com.pulsehub.api.api.dto.AdminDlqListPayload;
import com.pulsehub.api.api.dto.AdminDlqReplayPayload;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminOverviewResponse;
import com.pulsehub.api.api.dto.AdminPipelineRunItem;
import com.pulsehub.api.api.dto.AdminSafetyStatsPayload;
import com.pulsehub.api.api.dto.AdminSourceItem;
import com.pulsehub.api.api.dto.AdminSourcePatchRequest;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AdminAiBillingService;
import com.pulsehub.api.service.AdminOpsService;
import com.pulsehub.api.service.AdminOverviewService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin-only operations & observability endpoints protected by RBAC {@code role == "admin"}.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequireAuth(roles = {"admin"})
public class AdminController {

    private final AdminOverviewService adminOverviewService;
    private final AdminOpsService adminOpsService;
    private final AdminAiBillingService adminAiBillingService;

    public AdminController(AdminOverviewService adminOverviewService) {
        this(adminOverviewService, null, null);
    }

    public AdminController(
            AdminOverviewService adminOverviewService,
            ObjectProvider<AdminOpsService> adminOpsServiceProvider
    ) {
        this(adminOverviewService, adminOpsServiceProvider, null);
    }

    @Autowired
    public AdminController(
            AdminOverviewService adminOverviewService,
            ObjectProvider<AdminOpsService> adminOpsServiceProvider,
            ObjectProvider<AdminAiBillingService> adminAiBillingServiceProvider
    ) {
        this.adminOverviewService = adminOverviewService;
        this.adminOpsService = adminOpsServiceProvider != null ? adminOpsServiceProvider.getIfAvailable() : null;
        this.adminAiBillingService = adminAiBillingServiceProvider != null
                ? adminAiBillingServiceProvider.getIfAvailable()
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

    @PatchMapping("/sources/{sourceId}")
    public ApiResponse<AdminSourceItem> updateSourceEnabled(
            @PathVariable("sourceId") String sourceId,
            @Valid @RequestBody AdminSourcePatchRequest request
    ) {
        return ApiResponse.ok(adminOpsService.updateSourceEnabled(sourceId, request.enabled()));
    }

    @PostMapping("/sources/{sourceId}/reset-circuit")
    public ApiResponse<AdminOpsCommandPayload> resetSourceCircuit(
            @PathVariable("sourceId") String sourceId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(adminOpsService.resetSourceCircuit(sourceId, admin.userId()));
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
        return ApiResponse.ok(adminOpsService.triggerCrawl(sourceId, admin.userId()));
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
            @PathVariable("entryId") String entryId
    ) {
        return ApiResponse.ok(adminOpsService.replayDlqEntry(entryId));
    }

    @PostMapping("/ai-budget/reset-circuit")
    public ApiResponse<AdminAiBudgetPayload> resetAiBudgetCircuit() {
        return ApiResponse.ok(adminOpsService.resetAiBudgetCircuit());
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
        return ApiResponse.ok(adminAiBillingService.updateConfig(admin, request));
    }

    @PostMapping("/ai-budget/emergency-stop")
    public ApiResponse<AdminAiBudgetConfigPayload> setAiEmergencyStop(
            @Valid @RequestBody AdminAiEmergencyStopRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser admin = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(adminAiBillingService.setEmergencyStop(admin, request));
    }
}
