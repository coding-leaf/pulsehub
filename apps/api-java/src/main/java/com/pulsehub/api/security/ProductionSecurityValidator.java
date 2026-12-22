package com.pulsehub.api.security;

import com.pulsehub.api.config.PulseHubProperties;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Fail-fast production startup validator ensuring strong, distinct JWT and encryption secrets.
 * Runs strictly when {@code pulsehub.env} equals {@code "prod"} (case-insensitive).
 */
@Component
public class ProductionSecurityValidator implements SmartInitializingSingleton {

    private static final int MIN_SECRET_BYTES = 32;
    private static final List<String> FORBIDDEN_PLACEHOLDER_MARKERS = List.of(
            "placeholder",
            "change-this",
            "change-before-deploy"
    );

    private final PulseHubProperties properties;

    public ProductionSecurityValidator(PulseHubProperties properties) {
        this.properties = properties;
    }

    @Override
    public void afterSingletonsInstantiated() {
        validate();
    }

    public void validate() {
        String env = properties == null ? null : properties.env();
        if (env == null || !"prod".equalsIgnoreCase(env.trim())) {
            return;
        }

        PulseHubProperties.SecurityProperties security = properties.security();
        if (security == null) {
            throw new IllegalStateException("pulsehub.security configuration is required in prod");
        }

        String jwtSecret = validateSecret("JWT_SECRET", security.jwtSecret());
        String encryptionSecret = validateSecret("PULSEHUB_ENCRYPTION_SECRET", security.encryptionSecret());

        if (jwtSecret.equals(encryptionSecret)) {
            throw new IllegalStateException(
                    "PULSEHUB_ENCRYPTION_SECRET must not equal JWT_SECRET in prod"
            );
        }
    }

    private static String validateSecret(String secretName, String rawValue) {
        if (rawValue == null || rawValue.isBlank()) {
            throw new IllegalStateException(secretName + " must be configured and non-blank in prod");
        }
        String trimmed = rawValue.trim();
        if (trimmed.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    secretName + " must be at least " + MIN_SECRET_BYTES + " UTF-8 bytes in prod"
            );
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String marker : FORBIDDEN_PLACEHOLDER_MARKERS) {
            if (lower.contains(marker)) {
                throw new IllegalStateException(
                        secretName + " must not contain placeholder marker '" + marker + "' in prod"
                );
            }
        }
        return trimmed;
    }
}
