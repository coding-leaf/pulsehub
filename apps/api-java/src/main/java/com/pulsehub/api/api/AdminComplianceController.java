package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AdminComplianceRuleCreateRequest;
import com.pulsehub.api.api.dto.AdminComplianceRuleItem;
import com.pulsehub.api.api.dto.AdminComplianceRuleListResponse;
import com.pulsehub.api.api.dto.AdminComplianceRulePatchRequest;
import com.pulsehub.api.api.dto.AdminComplianceSummaryResponse;
import com.pulsehub.api.api.dto.AdminComplianceTestRequest;
import com.pulsehub.api.api.dto.AdminComplianceTestResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AdminGovernanceService.AdminActor;
import com.pulsehub.api.service.ComplianceLexiconService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * Admin compliance lexicon introspection, dynamic rule CRUD, and live testing endpoints.
 */
@RestController
@RequestMapping("/api/v1/admin/compliance")
@RequireAuth(roles = {"admin"})
public class AdminComplianceController {

    private final ComplianceLexiconService complianceLexiconService;

    public AdminComplianceController(ComplianceLexiconService complianceLexiconService) {
        this.complianceLexiconService = complianceLexiconService;
    }

    @GetMapping("/lexicon/summary")
    public ApiResponse<AdminComplianceSummaryResponse> getSummary() {
        return ApiResponse.ok(complianceLexiconService.getSummary());
    }

    @GetMapping("/rules")
    public ApiResponse<AdminComplianceRuleListResponse> listRules(
            @RequestParam(name = "rule_type", required = false) String ruleType,
            @RequestParam(name = "category", required = false) String category,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "enabled", required = false) Boolean enabled
    ) {
        return ApiResponse.ok(complianceLexiconService.listRules(ruleType, category, q, enabled));
    }

    @PostMapping("/rules")
    public ApiResponse<AdminComplianceRuleItem> createRule(
            @Valid @RequestBody AdminComplianceRuleCreateRequest request,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminActor actor = new AdminActor(admin, AuthContext.clientIp(httpRequest), traceId);
        return ApiResponse.ok(complianceLexiconService.createRule(request, actor));
    }

    @PatchMapping("/rules/{ruleId}")
    public ApiResponse<AdminComplianceRuleItem> updateRule(
            @PathVariable("ruleId") String ruleId,
            @Valid @RequestBody AdminComplianceRulePatchRequest request,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminActor actor = new AdminActor(admin, AuthContext.clientIp(httpRequest), traceId);
        return ApiResponse.ok(complianceLexiconService.updateRule(ruleId, request, actor));
    }

    @DeleteMapping("/rules/{ruleId}")
    public ApiResponse<Map<String, Object>> deleteRule(
            @PathVariable("ruleId") String ruleId,
            @RequestHeader(name = "X-Trace-Id", required = false) String traceId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        AdminActor actor = new AdminActor(admin, AuthContext.clientIp(httpRequest), traceId);
        complianceLexiconService.deleteRule(ruleId, actor);
        return ApiResponse.ok(Map.of("rule_id", ruleId, "deleted", true));
    }

    @PostMapping("/test")
    public ApiResponse<AdminComplianceTestResponse> testText(
            @Valid @RequestBody AdminComplianceTestRequest request
    ) {
        return ApiResponse.ok(complianceLexiconService.testText(request.text()));
    }
}
