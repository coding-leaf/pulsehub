package com.pulsehub.api.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Strongly typed configuration properties bound from {@code pulsehub.*}.
 */
@ConfigurationProperties(prefix = "pulsehub")
public record PulseHubProperties(
        String version,
        String env,
        String nosqlMode,
        List<String> corsAllowedOrigins
) {
}
