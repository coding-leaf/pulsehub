package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AdminPlanOrderPageResponse;
import com.pulsehub.api.api.dto.AdminRedemptionCodeItem;
import com.pulsehub.api.api.dto.AdminRedemptionPageResponse;
import com.pulsehub.api.api.dto.CreateRedemptionBatchRequest;
import com.pulsehub.api.api.dto.RedemptionBatchResponse;
import com.pulsehub.api.api.dto.RevokeRedemptionRequest;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AdminGovernanceService;
import com.pulsehub.api.service.BillingRedemptionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin endpoints for B2B seat redemption code batch issuance, listing, revocation, and plan order ledger.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequireAuth(roles = {"admin"})
public class AdminRedemptionController {

    private final BillingRedemptionService billingRedemptionService;

    public AdminRedemptionController(BillingRedemptionService billingRedemptionService) {
        this.billingRedemptionService = billingRedemptionService;
    }

    @PostMapping("/redemptions/batches")
    public ApiResponse<RedemptionBatchResponse> createBatch(
            @Valid @RequestBody CreateRedemptionBatchRequest request,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminGovernanceService.AdminActor actor = new AdminGovernanceService.AdminActor(
                admin, AuthContext.clientIp(httpRequest), traceId
        );
        return ApiResponse.ok(billingRedemptionService.createBatch(request, actor));
    }

    @GetMapping("/redemptions")
    public ApiResponse<AdminRedemptionPageResponse> listRedemptions(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "batch_id", required = false) String batchId,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ApiResponse.ok(billingRedemptionService.listAdminRedemptions(
                new BillingRedemptionService.AdminRedemptionQuery(status, batchId, q, page, size)
        ));
    }

    @PostMapping("/redemptions/{codeId}/revoke")
    public ApiResponse<AdminRedemptionCodeItem> revokeCode(
            @PathVariable("codeId") String codeId,
            @Valid @RequestBody(required = false) RevokeRedemptionRequest request,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminGovernanceService.AdminActor actor = new AdminGovernanceService.AdminActor(
                admin, AuthContext.clientIp(httpRequest), traceId
        );
        return ApiResponse.ok(billingRedemptionService.revokeCode(
                codeId, request != null ? request.reason() : null, actor
        ));
    }

    @GetMapping("/plan-orders")
    public ApiResponse<AdminPlanOrderPageResponse> listPlanOrders(
            @RequestParam(name = "source", required = false) String source,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ApiResponse.ok(billingRedemptionService.listAdminPlanOrders(
                new BillingRedemptionService.AdminPlanOrderQuery(source, q, page, size)
        ));
    }
}
