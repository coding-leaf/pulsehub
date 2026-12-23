package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.ReportTemplateDtos.CreateReportTemplateRequest;
import com.pulsehub.api.api.dto.ReportTemplateDtos.DeleteReportTemplateResponse;
import com.pulsehub.api.api.dto.ReportTemplateDtos.ReportTemplateItem;
import com.pulsehub.api.api.dto.ReportTemplateDtos.ReportTemplateListResponse;
import com.pulsehub.api.api.dto.ReportTemplateDtos.UpdateReportTemplateRequest;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.ReportTemplateService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated CRUD endpoints for custom AI intelligence report templates.
 */
@RestController
@RequestMapping("/api/v1/reports/templates")
@RequireAuth
public class ReportTemplateController {

    private final ReportTemplateService templateService;

    public ReportTemplateController(ReportTemplateService templateService) {
        this.templateService = templateService;
    }

    @GetMapping
    public ApiResponse<ReportTemplateListResponse> listTemplates(@CurrentUser AuthenticatedUser user) {
        return ApiResponse.ok(templateService.listTemplates(user));
    }

    @PostMapping
    public ApiResponse<ReportTemplateItem> createTemplate(
            @RequestBody CreateReportTemplateRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(templateService.createTemplate(user, request));
    }

    @PatchMapping("/{template_id}")
    public ApiResponse<ReportTemplateItem> updateTemplate(
            @PathVariable("template_id") String templateId,
            @RequestBody UpdateReportTemplateRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(templateService.updateTemplate(user, templateId, request));
    }

    @DeleteMapping("/{template_id}")
    public ApiResponse<DeleteReportTemplateResponse> deleteTemplate(
            @PathVariable("template_id") String templateId,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(templateService.deleteTemplate(user, templateId));
    }
}
