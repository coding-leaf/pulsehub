package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.HealthResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.service.HealthService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Health check endpoint for readiness probes and frontend status polling.
 */
@RestController
@RequestMapping("/api/v1")
public class HealthController {

    private final HealthService healthService;

    public HealthController(HealthService healthService) {
        this.healthService = healthService;
    }

    @GetMapping("/health")
    public ApiResponse<HealthResponse> getHealth() {
        return ApiResponse.ok(healthService.getHealth());
    }
}
