package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.IntelReportDtos.PublicShareResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.UnlockShareRequest;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.service.IntelReportService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Unauthenticated read-only external share endpoints with IP rate limiting and dynamic Fail-Closed sanitization.
 */
@RestController
@RequestMapping("/api/v1/public/shares")
public class PublicShareController {

    private final IntelReportService reportService;

    public PublicShareController(IntelReportService reportService) {
        this.reportService = reportService;
    }

    @GetMapping("/{token}")
    public ApiResponse<PublicShareResponse> getPublicShare(
            @PathVariable("token") String token,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(reportService.getPublicShare(token, AuthContext.clientIp(httpRequest)));
    }

    @PostMapping("/{token}/unlock")
    public ApiResponse<PublicShareResponse> unlockPublicShare(
            @PathVariable("token") String token,
            @RequestBody UnlockShareRequest request,
            HttpServletRequest httpRequest
    ) {
        String passcode = request != null ? request.passcode() : null;
        return ApiResponse.ok(reportService.unlockPublicShare(token, passcode, AuthContext.clientIp(httpRequest)));
    }
}
