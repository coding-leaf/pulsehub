package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AdminAuditLogPageResponse;
import com.pulsehub.api.api.dto.AdminEventBlockPayload;
import com.pulsehub.api.api.dto.AdminEventBlockRequest;
import com.pulsehub.api.api.dto.AdminUserItem;
import com.pulsehub.api.api.dto.AdminUserPageResponse;
import com.pulsehub.api.api.dto.AdminUserPatchRequest;
import com.pulsehub.api.api.dto.AdminUserRevokeSessionsPayload;
import com.pulsehub.api.api.dto.AdminUserRevokeSessionsRequest;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AdminAuditLogService;
import com.pulsehub.api.service.AdminGovernanceService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin content governance, user management, and audit-log endpoints protected by RBAC {@code role == "admin"}.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequireAuth(roles = {"admin"})
public class AdminGovernanceController {

    private final AdminGovernanceService adminGovernanceService;
    private final AdminAuditLogService adminAuditLogService;

    public AdminGovernanceController(
            AdminGovernanceService adminGovernanceService,
            AdminAuditLogService adminAuditLogService
    ) {
        this.adminGovernanceService = adminGovernanceService;
        this.adminAuditLogService = adminAuditLogService;
    }

    @PostMapping("/events/{eventId}/block")
    public ApiResponse<AdminEventBlockPayload> blockEvent(
            @PathVariable("eventId") String eventId,
            @Valid @RequestBody(required = false) AdminEventBlockRequest request,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminGovernanceService.AdminActor actor = new AdminGovernanceService.AdminActor(
                admin, AuthContext.clientIp(httpRequest), traceId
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
        return ApiResponse.ok(adminGovernanceService.listUsers(
                new AdminGovernanceService.AdminUserQuery(q, status, role, planTier, page, pageSize)
        ));
    }

    @PatchMapping("/users/{userId}")
    public ApiResponse<AdminUserItem> updateUser(
            @PathVariable("userId") String userId,
            @Valid @RequestBody AdminUserPatchRequest request,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminGovernanceService.AdminActor actor = new AdminGovernanceService.AdminActor(
                admin, AuthContext.clientIp(httpRequest), traceId
        );
        return ApiResponse.ok(adminGovernanceService.updateUser(userId, request, actor));
    }

    @PostMapping("/users/{userId}/revoke-sessions")
    public ApiResponse<AdminUserRevokeSessionsPayload> revokeUserSessions(
            @PathVariable("userId") String userId,
            @Valid @RequestBody(required = false) AdminUserRevokeSessionsRequest request,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminGovernanceService.AdminActor actor = new AdminGovernanceService.AdminActor(
                admin, AuthContext.clientIp(httpRequest), traceId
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
        return ApiResponse.ok(adminAuditLogService.listAuditLogs(
                new AdminAuditLogService.AdminAuditLogQuery(action, actorUserId, targetType, page, pageSize)
        ));
    }
}
