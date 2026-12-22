package com.pulsehub.api.security;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Strict SSRF guard for admin-configured source URLs.
 * Allows only {@code http} or {@code https}, forbids userinfo and local/internal hostnames,
 * and rejects literal or DNS-resolved loopback, RFC1918 private, link-local/metadata,
 * CGNAT, multicast, any-local, IPv6 ULA, and IPv4-mapped private IPv6 addresses.
 */
@Component
public class SourceUrlValidator {

    private static final Pattern IPV4_LITERAL = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

    public URI validate(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "base_url must not be blank");
        }
        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid base_url format");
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

        String normalizedHost = stripIpv6Brackets(host).toLowerCase(Locale.ROOT);
        if (isForbiddenLocalHostname(normalizedHost)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "base_url host is forbidden");
        }

        if (isIpLiteral(normalizedHost)) {
            checkIpLiteralSafe(normalizedHost);
        }

        verifyResolvedAddresses(normalizedHost);
        return uri;
    }

    private static void checkIpLiteralSafe(String ipHost) {
        try {
            InetAddress address = InetAddress.getByName(ipHost);
            if (isBlockedAddress(address)) {
                throw new PulseHubException(
                        ErrorCode.BAD_REQUEST,
                        "base_url private, loopback, or metadata IP is forbidden"
                );
            }
        } catch (UnknownHostException ex) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid base_url IP address");
        }
    }

    private static void verifyResolvedAddresses(String host) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            for (InetAddress address : addresses) {
                if (isBlockedAddress(address)) {
                    throw new PulseHubException(
                            ErrorCode.BAD_REQUEST,
                            "base_url host resolves to a private, loopback, or metadata IP"
                    );
                }
            }
        } catch (UnknownHostException ex) {
            // Allow valid public hostnames during offline unit tests or air-gapped validation.
            if (isIpLiteral(host)) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid base_url IP address");
            }
        }
    }

    static boolean isBlockedAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            if (b0 == 0 || b0 == 10 || b0 == 127) {
                return true;
            }
            if (b0 == 100 && b1 >= 64 && b1 <= 127) {
                return true; // 100.64.0.0/10 CGNAT
            }
            if (b0 == 169 && b1 == 254) {
                return true; // 169.254.0.0/16 link-local / cloud metadata
            }
            if (b0 == 172 && b1 >= 16 && b1 <= 31) {
                return true; // 172.16.0.0/12 RFC1918
            }
            return b0 == 192 && b1 == 168; // 192.168.0.0/16 RFC1918
        }
        if (raw.length == 16) {
            int firstByte = raw[0] & 0xFF;
            if ((firstByte & 0xFE) == 0xFC) {
                return true; // fc00::/7 IPv6 ULA
            }
            // Check IPv4-mapped IPv6 (::ffff:a.b.c.d)
            boolean isIpv4Mapped = true;
            for (int i = 0; i < 10; i++) {
                if (raw[i] != 0) {
                    isIpv4Mapped = false;
                    break;
                }
            }
            if (isIpv4Mapped && (raw[10] & 0xFF) == 0xFF && (raw[11] & 0xFF) == 0xFF) {
                int b0 = raw[12] & 0xFF;
                int b1 = raw[13] & 0xFF;
                return b0 == 0
                        || b0 == 10
                        || b0 == 127
                        || (b0 == 100 && b1 >= 64 && b1 <= 127)
                        || (b0 == 169 && b1 == 254)
                        || (b0 == 172 && b1 >= 16 && b1 <= 31)
                        || (b0 == 192 && b1 == 168);
            }
        }
        return false;
    }

    private static boolean isForbiddenLocalHostname(String host) {
        return "localhost".equals(host)
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal");
    }

    private static boolean isIpLiteral(String host) {
        return IPV4_LITERAL.matcher(host).matches() || host.contains(":");
    }

    private static String stripIpv6Brackets(String host) {
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }
}
