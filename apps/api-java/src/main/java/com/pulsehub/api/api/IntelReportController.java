package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.IntelReportDtos.CreateReportShareRequest;
import com.pulsehub.api.api.dto.IntelReportDtos.CreateReportShareResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.DeleteReportResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.GenerateReportRequest;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportDetailResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportListResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportShareItem;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportShareListResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.UpdateReportRequest;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.IntelReportService;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated endpoints for the AI Intelligence Report workbench and share link management.
 */
@RestController
@RequestMapping("/api/v1/reports")
@RequireAuth
public class IntelReportController {

    private static final MediaType TEXT_MARKDOWN_UTF8 = new MediaType("text", "markdown", StandardCharsets.UTF_8);

    private final IntelReportService reportService;

    public IntelReportController(IntelReportService reportService) {
        this.reportService = reportService;
    }

    @GetMapping
    public ApiResponse<ReportListResponse> listReports(
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(reportService.listReports(user, page, size));
    }

    @PostMapping("/generate")
    public ResponseEntity<ApiResponse<ReportDetailResponse>> generateReport(
            @RequestBody GenerateReportRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ResponseEntity.accepted().body(ApiResponse.ok(reportService.generateReport(user, request)));
    }

    @PostMapping("/{report_id}/retry")
    public ResponseEntity<ApiResponse<ReportDetailResponse>> retryReport(
            @PathVariable("report_id") String reportId,
            @CurrentUser AuthenticatedUser user
    ) {
        return ResponseEntity.accepted().body(ApiResponse.ok(reportService.retryReport(user, reportId)));
    }

    @GetMapping("/{report_id}")
    public ApiResponse<ReportDetailResponse> getReportDetail(
            @PathVariable("report_id") String reportId,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(reportService.getReportDetail(user, reportId));
    }

    @PatchMapping("/{report_id}")
    public ApiResponse<ReportDetailResponse> updateReport(
            @PathVariable("report_id") String reportId,
            @RequestBody UpdateReportRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(reportService.updateReport(user, reportId, request));
    }

    @DeleteMapping("/{report_id}")
    public ApiResponse<DeleteReportResponse> deleteReport(
            @PathVariable("report_id") String reportId,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(reportService.deleteReport(user, reportId));
    }

    @GetMapping(value = "/{report_id}/export", produces = "text/markdown; charset=UTF-8")
    public ResponseEntity<String> exportReport(
            @PathVariable("report_id") String reportId,
            @RequestParam(name = "format", defaultValue = "markdown") String format,
            @CurrentUser AuthenticatedUser user
    ) {
        String markdown = reportService.exportReportMarkdown(user, reportId, format);
        String safeFileId = reportId.replaceAll("[^a-zA-Z0-9._-]", "_");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(TEXT_MARKDOWN_UTF8);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("pulsehub-report-" + safeFileId + ".md", StandardCharsets.UTF_8)
                .build());
        return ResponseEntity.ok()
                .headers(headers)
                .body(markdown);
    }

    @GetMapping("/{report_id}/shares")
    public ApiResponse<ReportShareListResponse> listShares(
            @PathVariable("report_id") String reportId,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(reportService.listShares(user, reportId));
    }

    @PostMapping("/{report_id}/shares")
    public ApiResponse<CreateReportShareResponse> createShare(
            @PathVariable("report_id") String reportId,
            @RequestBody(required = false) CreateReportShareRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(reportService.createShare(user, reportId, request));
    }

    @DeleteMapping("/{report_id}/shares/{share_id}")
    public ApiResponse<ReportShareItem> revokeShare(
            @PathVariable("report_id") String reportId,
            @PathVariable("share_id") String shareId,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(reportService.revokeShare(user, reportId, shareId));
    }
}
