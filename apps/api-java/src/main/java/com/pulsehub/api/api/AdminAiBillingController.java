package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AdminAiBillingResponse;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigPayload;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigUpdateRequest;
import com.pulsehub.api.api.dto.AdminAiBudgetPayload;
import com.pulsehub.api.api.dto.AdminAiEmergencyStopRequest;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AdminAiBillingService;
import com.pulsehub.api.service.AdminAuditLogService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin AI budget, emergency-stop, and billing endpoints protected by RBAC {@code role == "admin"}.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequireAuth(roles = {"admin"})
public class AdminAiBillingController {

    private final AdminAiBillingService adminAiBillingService;
    private final AdminAuditLogService adminAuditLogService;

    public AdminAiBillingController(
            AdminAiBillingService adminAiBillingService,
            ObjectProvider<AdminAuditLogService> adminAuditLogServiceProvider
    ) {
        this.adminAiBillingService = adminAiBillingService;
        this.adminAuditLogService = adminAuditLogServiceProvider != null
                ? adminAuditLogServiceProvider.getIfAvailable()
                : null;
    }

    @PostMapping("/ai-budget/reset-circuit")
    public ApiResponse<AdminAiBudgetPayload> resetAiBudgetCircuit(
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminAiBudgetPayload result = adminAiBillingService.resetAiBudgetCircuit();
        recordAudit(
                admin, httpRequest, "ai_budget.reset_circuit", "ai_budget",
                result.day() != null ? result.day() : "today", null,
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
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminAiBudgetConfigPayload result = adminAiBillingService.updateConfig(admin, request);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("daily_budget_usd", result.dailyBudgetUsd());
        after.put("daily_token_limit", result.dailyTokenLimit());
        after.put("prompt_usd_per_1m", result.promptUsdPer1m());
        after.put("completion_usd_per_1m", result.completionUsdPer1m());
        after.put("usd_to_cny_rate", result.usdToCnyRate());
        recordAudit(admin, httpRequest, "ai_budget.config", "ai_budget", "global", null, after);
        return ApiResponse.ok(result);
    }

    @PostMapping("/ai-budget/emergency-stop")
    public ApiResponse<AdminAiBudgetConfigPayload> setAiEmergencyStop(
            @Valid @RequestBody AdminAiEmergencyStopRequest request,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminAiBudgetConfigPayload result = adminAiBillingService.setEmergencyStop(admin, request);
        recordAudit(
                admin, httpRequest, "ai_budget.emergency_stop", "ai_budget", "global",
                request.reason(), Map.of("emergency_stop", result.emergencyStop())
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
            Map<String, Object> after
    ) {
        if (adminAuditLogService == null) {
            return;
        }
        adminAuditLogService.record(new AdminAuditLogService.AuditEntryInput(
                admin, AuthContext.clientIp(httpRequest), action, targetType, targetId, reason, null, after
        ));
    }
}
