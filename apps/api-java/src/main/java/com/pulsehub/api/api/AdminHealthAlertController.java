package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AdminOpsAlertConfigPayload;
import com.pulsehub.api.api.dto.AdminOpsAlertConfigUpdateRequest;
import com.pulsehub.api.api.dto.AdminOpsAlertTestPayload;
import com.pulsehub.api.api.dto.AdminSystemHealthPayload;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AdminOpsAlertService;
import com.pulsehub.api.service.AdminSystemHealthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin system-health and operational alert endpoints protected by RBAC {@code role == "admin"}.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequireAuth(roles = {"admin"})
public class AdminHealthAlertController {

    private final AdminSystemHealthService adminSystemHealthService;
    private final AdminOpsAlertService adminOpsAlertService;

    public AdminHealthAlertController(
            AdminSystemHealthService adminSystemHealthService,
            AdminOpsAlertService adminOpsAlertService
    ) {
        this.adminSystemHealthService = adminSystemHealthService;
        this.adminOpsAlertService = adminOpsAlertService;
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
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(adminOpsAlertService.updateConfig(request, admin, AuthContext.clientIp(httpRequest)));
    }

    @PostMapping("/ops/alerts/test")
    public ApiResponse<AdminOpsAlertTestPayload> testOpsAlert(
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(adminOpsAlertService.sendTestAlert(admin, AuthContext.clientIp(httpRequest)));
    }
}
