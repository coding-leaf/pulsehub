package com.pulsehub.api.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * Strongly typed configuration properties bound from {@code pulsehub.*}.
 */
@ConfigurationProperties(prefix = "pulsehub")
public record PulseHubProperties(
        String version,
        String env,
        String nosqlMode,
        String publicBaseUrl,
        String webBaseUrl,
        List<String> corsAllowedOrigins,
        SecurityProperties security,
        QuotasProperties quotas,
        WebhookProperties webhook,
        SmtpProperties smtp,
        AuthProperties auth,
        OpsAlertProperties opsAlert
) {

    @ConstructorBinding
    public PulseHubProperties {
        publicBaseUrl = (publicBaseUrl == null || publicBaseUrl.isBlank())
                ? "http://127.0.0.1:8080"
                : publicBaseUrl.replaceAll("/+$", "");
        webBaseUrl = (webBaseUrl == null || webBaseUrl.isBlank())
                ? "http://127.0.0.1:5173"
                : webBaseUrl.replaceAll("/+$", "");
        security = security != null ? security : new SecurityProperties(null, 86400L, null, null, null);
        quotas = quotas != null ? quotas : new QuotasProperties(null, null);
        webhook = webhook != null ? webhook : new WebhookProperties(false);
        smtp = smtp != null ? smtp : new SmtpProperties("", 465, "", "", "noreply@pulsehub.local");
        auth = auth != null ? auth : new AuthProperties(600, 60, 5, true, "", "");
        opsAlert = opsAlert != null ? opsAlert : new OpsAlertProperties("", "", 1800, 10, 120, 120000L);
    }

    public PulseHubProperties(
            String version,
            String env,
            String nosqlMode,
            String publicBaseUrl,
            String webBaseUrl,
            List<String> corsAllowedOrigins,
            SecurityProperties security,
            QuotasProperties quotas,
            WebhookProperties webhook,
            SmtpProperties smtp,
            AuthProperties auth
    ) {
        this(version, env, nosqlMode, publicBaseUrl, webBaseUrl, corsAllowedOrigins,
                security, quotas, webhook, smtp, auth, null);
    }

    public PulseHubProperties(
            String version,
            String env,
            String nosqlMode,
            String publicBaseUrl,
            String webBaseUrl,
            List<String> corsAllowedOrigins,
            SecurityProperties security,
            QuotasProperties quotas,
            WebhookProperties webhook,
            SmtpProperties smtp
    ) {
        this(version, env, nosqlMode, publicBaseUrl, webBaseUrl, corsAllowedOrigins,
                security, quotas, webhook, smtp, null, null);
    }

    public record SecurityProperties(
            String jwtSecret,
            long jwtTtlSeconds,
            String encryptionSecret,
            String bootstrapAdminEmail,
            String bootstrapAdminPassword
    ) {
        public SecurityProperties {
            jwtSecret = (jwtSecret == null || jwtSecret.isBlank())
                    ? "dev-placeholder-change-before-deploy-32bytes-min"
                    : jwtSecret;
            jwtTtlSeconds = jwtTtlSeconds > 0 ? jwtTtlSeconds : 86400L;
        }
    }

    public record QuotasProperties(
            TierQuota betaFree,
            TierQuota pro
    ) {
        public QuotasProperties {
            betaFree = betaFree != null ? betaFree : new TierQuota(10, 100, 50, 30, 500, 20, 10);
            pro = pro != null ? pro : new TierQuota(100, 5000, 1000, 500, 10000, 200, 100);
        }

        public TierQuota forPlan(String planTier) {
            return "pro".equalsIgnoreCase(planTier) ? pro : betaFree;
        }
    }

    public record TierQuota(
            int radarLimit,
            int radarMatches,
            int webhookPushes,
            int exports,
            int apiRequests,
            int aiQaPerDay,
            int radarDigestsPerDay
    ) {
        public TierQuota {
            radarLimit = radarLimit > 0 ? radarLimit : 10;
            radarMatches = radarMatches > 0 ? radarMatches : 100;
            webhookPushes = webhookPushes > 0 ? webhookPushes : 50;
            exports = exports > 0 ? exports : 30;
            apiRequests = apiRequests > 0 ? apiRequests : 500;
            aiQaPerDay = aiQaPerDay > 0 ? aiQaPerDay : 20;
            radarDigestsPerDay = radarDigestsPerDay > 0 ? radarDigestsPerDay : 10;
        }

        public TierQuota(
                int radarLimit,
                int radarMatches,
                int webhookPushes,
                int exports,
                int apiRequests
        ) {
            this(radarLimit, radarMatches, webhookPushes, exports, apiRequests, 20, 10);
        }
    }

    public record WebhookProperties(boolean allowCustomHosts) {
    }

    public record SmtpProperties(
            String host,
            int port,
            String user,
            String pass,
            String from
    ) {
        public SmtpProperties {
            port = port > 0 ? port : 465;
            from = (from == null || from.isBlank()) ? "noreply@pulsehub.local" : from;
        }
    }

    public record AuthProperties(
            int otpTtlSeconds,
            int otpCooldownSeconds,
            int otpMaxAttempts,
            boolean devCodePreview,
            String turnstileSiteKey,
            String turnstileSecretKey
    ) {
        public AuthProperties {
            otpTtlSeconds = otpTtlSeconds > 0 ? otpTtlSeconds : 600;
            otpCooldownSeconds = otpCooldownSeconds > 0 ? otpCooldownSeconds : 60;
            otpMaxAttempts = otpMaxAttempts > 0 ? otpMaxAttempts : 5;
            turnstileSiteKey = turnstileSiteKey != null ? turnstileSiteKey.trim() : "";
            turnstileSecretKey = turnstileSecretKey != null ? turnstileSecretKey.trim() : "";
        }
    }

    public record OpsAlertProperties(
            String webhookUrl,
            String email,
            int cooldownSeconds,
            int dlqThreshold,
            int workerHeartbeatMaxAgeSeconds,
            long pollDelayMs
    ) {
        public OpsAlertProperties {
            webhookUrl = webhookUrl != null ? webhookUrl.trim() : "";
            email = email != null ? email.trim() : "";
            cooldownSeconds = cooldownSeconds > 0 ? cooldownSeconds : 1800;
            dlqThreshold = dlqThreshold > 0 ? dlqThreshold : 10;
            workerHeartbeatMaxAgeSeconds = workerHeartbeatMaxAgeSeconds > 0 ? workerHeartbeatMaxAgeSeconds : 120;
            pollDelayMs = pollDelayMs > 0 ? pollDelayMs : 120000L;
        }
    }
}
