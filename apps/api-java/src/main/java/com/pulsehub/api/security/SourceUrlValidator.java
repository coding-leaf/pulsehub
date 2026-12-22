package com.pulsehub.api.security;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Strict SSRF guard for admin-configured source URLs.
 * Allows only {@code http} or {@code https}, forbids userinfo and local/internal hostnames,
 * and delegates IP/DNS validation to {@link SafeUrlValidator}.
 */
@Component
public class SourceUrlValidator {

    public URI validate(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "base_url must not be blank");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid base_url format", ex);
        }

        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "base_url must use http:// or https://");
        }
        if (uri.getRawUserInfo() != null && !uri.getRawUserInfo().isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "base_url must not contain userinfo");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "base_url missing host");
        }

        String normalizedHost = SafeUrlValidator.stripIpv6Brackets(host).toLowerCase(Locale.ROOT);
        if (SafeUrlValidator.isForbiddenLocalHostname(normalizedHost)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "base_url host is forbidden");
        }

        if (SafeUrlValidator.isIpLiteral(normalizedHost)) {
            SafeUrlValidator.checkIpLiteralSafe(normalizedHost, "base_url");
        }

        // Allow valid public hostnames during offline unit tests or air-gapped validation.
        SafeUrlValidator.verifyResolvedAddresses(normalizedHost, "base_url");
        return uri;
    }

    static boolean isBlockedAddress(InetAddress address) {
        return SafeUrlValidator.isBlockedAddress(address);
    }
}
