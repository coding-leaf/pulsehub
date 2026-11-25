package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.HealthResponse;
import com.pulsehub.api.config.PulseHubProperties;
import org.springframework.stereotype.Service;

/**
 * Control-plane health status provider.
 */
@Service
public class HealthService {

    private final PulseHubProperties properties;

    public HealthService(PulseHubProperties properties) {
        this.properties = properties;
    }

    public HealthResponse getHealth() {
        return new HealthResponse(
                "pulsehub-api",
                "UP",
                properties.version(),
                properties.env(),
                properties.nosqlMode()
        );
    }
}
