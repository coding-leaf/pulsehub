package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.BillingPlansResponse;
import com.pulsehub.api.api.dto.RedeemPlanCodeRequest;
import com.pulsehub.api.api.dto.RedeemPlanCodeResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.BillingRedemptionService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated user billing, plan comparison, and B2B seat redemption code endpoints.
 */
@RestController
@RequestMapping("/api/v1/billing")
@RequireAuth
public class BillingController {

    private final BillingRedemptionService billingRedemptionService;

    public BillingController(BillingRedemptionService billingRedemptionService) {
        this.billingRedemptionService = billingRedemptionService;
    }

    @GetMapping("/plans")
    public ApiResponse<BillingPlansResponse> getPlans(@CurrentUser AuthenticatedUser user) {
        return ApiResponse.ok(billingRedemptionService.getBillingPlans(user));
    }

    @PostMapping("/redeem")
    public ApiResponse<RedeemPlanCodeResponse> redeem(
            @Valid @RequestBody RedeemPlanCodeRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(billingRedemptionService.redeem(user, request.code()));
    }
}
