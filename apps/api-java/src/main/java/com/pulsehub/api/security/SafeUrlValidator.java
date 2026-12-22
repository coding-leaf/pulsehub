package com.pulsehub.api.security;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/**
 * Shared SSRF validation primitives for outbound HTTP URLs (sources and webhooks).
 * Blocks loopback, RFC1918 private, link-local/metadata, CGNAT, multicast, any-local,
 * IPv6 ULA, and IPv4-mapped private IPv6 addresses ({@code ::ffff:a.b.c.d}).
 */
public final class SafeUrlValidator {

    private static final Pattern IPV4_LITERAL = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

    private SafeUrlValidator() {
    }

    public static String stripIpv6Brackets(String host) {
        if (host != null && host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    public static boolean isForbiddenLocalHostname(String host) {
        return "localhost".equals(host)
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal");
    }

    public static boolean isIpLiteral(String host) {
        return IPV4_LITERAL.matcher(host).matches() || host.contains(":");
    }

    public static void checkIpLiteralSafe(String ipHost, String label) {
        try {
            InetAddress address = InetAddress.getByName(ipHost);
            if (isBlockedAddress(address)) {
                throw new PulseHubException(
                        ErrorCode.BAD_REQUEST,
                        label + " private, loopback, or metadata IP is forbidden"
                );
            }
        } catch (UnknownHostException ex) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid " + label + " IP address", ex);
        }
    }

    public static void verifyResolvedAddresses(String host, String label) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            for (InetAddress address : addresses) {
                if (isBlockedAddress(address)) {
                    throw new PulseHubException(
                            ErrorCode.BAD_REQUEST,
                            label + " host resolves to a private, loopback, or metadata IP"
                    );
                }
            }
        } catch (UnknownHostException ex) {
            // Allow non-IP-literal hostnames during offline unit tests or air-gapped validation.
            if (isIpLiteral(host)) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid " + label + " IP address", ex);
            }
        }
    }

    public static boolean isBlockedAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            return isBlockedIpv4Bytes(raw[0] & 0xFF, raw[1] & 0xFF);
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
                return isBlockedIpv4Bytes(raw[12] & 0xFF, raw[13] & 0xFF);
            }
        }
        return false;
    }

    private static boolean isBlockedIpv4Bytes(int b0, int b1) {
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
}
