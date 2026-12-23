package com.pulsehub.api.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.AdminPlanOrderPageResponse;
import com.pulsehub.api.api.dto.AdminPlanOrderPageResponse.AdminPlanOrderSummary;
import com.pulsehub.api.api.dto.AdminRedemptionCodeItem;
import com.pulsehub.api.api.dto.AdminRedemptionPageResponse;
import com.pulsehub.api.api.dto.AdminRedemptionPageResponse.AdminRedemptionSummary;
import com.pulsehub.api.api.dto.BillingPlanItemDto;
import com.pulsehub.api.api.dto.BillingPlansResponse;
import com.pulsehub.api.api.dto.CurrentPlanInfoDto;
import com.pulsehub.api.api.dto.GeneratedRedemptionCodeItemDto;
import com.pulsehub.api.api.dto.PlanOrderItemDto;
import com.pulsehub.api.api.dto.RedeemPlanCodeResponse;
import com.pulsehub.api.api.dto.RedemptionBatchResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.security.AuthInterceptor;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.service.BillingRedemptionService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {
        BillingController.class,
        AdminRedemptionController.class
})
@Import({
        GlobalExceptionHandler.class,
        WebConfig.class,
        AuthInterceptor.class,
        JwtTokenProvider.class
})
class BillingAndAdminRedemptionControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private BillingRedemptionService billingRedemptionService;

    @Test
    void enforcesAuthAndAdminRbacOnBillingAndRedemptionEndpoints() throws Exception {
        mockMvc.perform(get("/api/v1/billing/plans"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        mockMvc.perform(post("/api/v1/billing/redeem")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"PH-PRO-2345-6789-ABCD"}
                                """))
                .andExpect(status().isUnauthorized());

        String userToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_01", "alice@example.com", "user", "beta_free"));

        mockMvc.perform(get("/api/v1/admin/redemptions")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        mockMvc.perform(post("/api/v1/admin/redemptions/batches")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"count":1,"duration_days":30}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        mockMvc.perform(get("/api/v1/admin/plan-orders")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
    }

    @Test
    void servesSnakeCaseBillingPlansAndRedeemResponsesAndErrorMappings() throws Exception {
        String userToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_01", "alice@example.com", "user", "beta_free"));
        Instant now = Instant.parse("2026-12-23T10:00:00Z");
        Instant until = Instant.parse("2027-01-22T10:00:00Z");

        PlanOrderItemDto order = new PlanOrderItemDto(
                "ord_01", "usr_01", "alice@example.com", "redemption_code",
                "rcd_01", "bat_01", "PH-PRO-****-ABCD",
                "beta_free", "pro", 30, now, until, 29.0, "completed", now
        );

        when(billingRedemptionService.getBillingPlans(any()))
                .thenReturn(new BillingPlansResponse(
                        new CurrentPlanInfoDto("beta_free", null, false),
                        List.of(
                                new BillingPlanItemDto("beta_free", "公测免费版", 0, 10, 100, 50, 30, 500, 20, 10),
                                new BillingPlanItemDto("pro", "专业版 Pro", 29, 100, 5000, 1000, 500, 10000, 200, 100)
                        ),
                        List.of(order)
                ));

        mockMvc.perform(get("/api/v1/billing/plans")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.current_plan.plan_tier").value("beta_free"))
                .andExpect(jsonPath("$.data.current_plan.is_permanent").value(false))
                .andExpect(jsonPath("$.data.plans[1].plan_tier").value("pro"))
                .andExpect(jsonPath("$.data.plans[1].monthly_price_cny").value(29.0))
                .andExpect(jsonPath("$.data.orders[0].code_masked").value("PH-PRO-****-ABCD"));

        when(billingRedemptionService.redeem(any(), eq("PH-PRO-2345-6789-ABCD")))
                .thenReturn(new RedeemPlanCodeResponse("pro", until, "fresh.jwt.token", order));

        mockMvc.perform(post("/api/v1/billing/redeem")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"PH-PRO-2345-6789-ABCD"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.plan_tier").value("pro"))
                .andExpect(jsonPath("$.data.access_token").value("fresh.jwt.token"))
                .andExpect(jsonPath("$.data.order.order_id").value("ord_01"));

        when(billingRedemptionService.redeem(any(), eq("PH-PRO-RATE-LIMT-TEST")))
                .thenThrow(new PulseHubException(ErrorCode.RATE_LIMITED, "rate limit exceeded"));

        mockMvc.perform(post("/api/v1/billing/redeem")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"PH-PRO-RATE-LIMT-TEST"}
                                """))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(42901));
    }

    @Test
    void servesAdminRedemptionBatchListRevokeAndOrderEndpoints() throws Exception {
        String adminToken = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro"));
        Instant now = Instant.parse("2026-12-23T10:00:00Z");

        when(billingRedemptionService.createBatch(any(), any()))
                .thenReturn(new RedemptionBatchResponse(
                        "bat_01", "pro", 30, 1, null, "研究团队", 29.0, now,
                        List.of(new GeneratedRedemptionCodeItemDto("rcd_01", "PH-PRO-2345-6789-ABCD", "PH-PRO-****-ABCD"))
                ));

        mockMvc.perform(post("/api/v1/admin/redemptions/batches")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"count":1,"target_plan_tier":"pro","duration_days":30,"seat_note":"研究团队"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.batch_id").value("bat_01"))
                .andExpect(jsonPath("$.data.reference_price_cny_each").value(29.0))
                .andExpect(jsonPath("$.data.codes[0].code").value("PH-PRO-2345-6789-ABCD"))
                .andExpect(jsonPath("$.data.codes[0].code_masked").value("PH-PRO-****-ABCD"));

        AdminRedemptionCodeItem codeItem = new AdminRedemptionCodeItem(
                "rcd_01", "bat_01", "PH-PRO-****-ABCD", "pro", 30, "研究团队",
                "active", null, null, null, null, null, null, null, "admin@pulsehub.local", now
        );
        when(billingRedemptionService.listAdminRedemptions(any()))
                .thenReturn(new AdminRedemptionPageResponse(
                        List.of(codeItem), 1, 20, 1L,
                        new AdminRedemptionSummary(1, 0, 0, 0)
                ));

        mockMvc.perform(get("/api/v1/admin/redemptions?status=active&page=1&size=20")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.active").value(1))
                .andExpect(jsonPath("$.data.items[0].code_masked").value("PH-PRO-****-ABCD"));

        AdminRedemptionCodeItem revokedItem = new AdminRedemptionCodeItem(
                "rcd_01", "bat_01", "PH-PRO-****-ABCD", "pro", 30, "研究团队",
                "revoked", null, null, null, null, "admin@pulsehub.local", now, "取消", "admin@pulsehub.local", now
        );
        when(billingRedemptionService.revokeCode(eq("rcd_01"), eq("取消"), any()))
                .thenReturn(revokedItem);

        mockMvc.perform(post("/api/v1/admin/redemptions/rcd_01/revoke")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"reason":"取消"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("revoked"))
                .andExpect(jsonPath("$.data.revoke_reason").value("取消"));

        when(billingRedemptionService.listAdminPlanOrders(any()))
                .thenReturn(new AdminPlanOrderPageResponse(
                        List.of(), 1, 20, 0L,
                        new AdminPlanOrderSummary(0, 0, 0, 0.0, 2)
                ));

        mockMvc.perform(get("/api/v1/admin/plan-orders?page=1&size=20")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.active_pro_users").value(2));
    }
}
