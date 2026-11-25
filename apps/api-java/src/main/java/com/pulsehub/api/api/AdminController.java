package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AdminOverviewResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AdminOverviewService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin-only overview probe protected by RBAC {@code role == "admin"}.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequireAuth(roles = {"admin"})
public class AdminController {

    private final AdminOverviewService adminOverviewService;

    public AdminController(AdminOverviewService adminOverviewService) {
        this.adminOverviewService = adminOverviewService;
    }

    @GetMapping("/overview")
    public ApiResponse<AdminOverviewResponse> getOverview() {
        return ApiResponse.ok(adminOverviewService.getOverview());
    }
}
