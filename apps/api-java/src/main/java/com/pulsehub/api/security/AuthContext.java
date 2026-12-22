package com.pulsehub.api.security;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Optional;

/**
 * Request-scoped accessor for the authenticated principal bound by {@link AuthInterceptor}
 * and trusted-proxy-aware client IP extraction for rate limiting.
 */
public final class AuthContext {

    public static final String REQUEST_ATTRIBUTE = "pulsehub.auth.user";

    private AuthContext() {
    }

    public static void setCurrentUser(HttpServletRequest request, AuthenticatedUser user) {
        if (request != null && user != null) {
            request.setAttribute(REQUEST_ATTRIBUTE, user);
        }
    }

    public static Optional<AuthenticatedUser> currentUser(HttpServletRequest request) {
        if (request == null) {
            return Optional.empty();
        }
        Object attr = request.getAttribute(REQUEST_ATTRIBUTE);
        if (attr instanceof AuthenticatedUser user) {
            return Optional.of(user);
        }
        return Optional.empty();
    }

    public static AuthenticatedUser requireUser(HttpServletRequest request) {
        return currentUser(request)
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "authentication required"));
    }

    public static String clientIp(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        String remoteAddr = request.getRemoteAddr();
        if (remoteAddr == null || remoteAddr.isBlank()) {
            return "unknown";
        }
        String trimmedRemote = remoteAddr.trim();
        if (!isTrustedProxy(trimmedRemote)) {
            return trimmedRemote;
        }

        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }

        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            String firstHop = comma >= 0 ? forwarded.substring(0, comma) : forwarded;
            if (!firstHop.isBlank()) {
                return firstHop.trim();
            }
        }
        return trimmedRemote;
    }

    static boolean isTrustedProxy(String rawAddress) {
        if (rawAddress == null || rawAddress.isBlank()) {
            return false;
        }
        String candidate = rawAddress.trim();
        if (candidate.startsWith("[") && candidate.endsWith("]") && candidate.length() > 2) {
            candidate = candidate.substring(1, candidate.length() - 1);
        }
        int zoneIdx = candidate.indexOf('%');
        if (zoneIdx > 0) {
            candidate = candidate.substring(0, zoneIdx);
        }

        byte[] ipv4 = parseIpv4Literal(candidate);
        if (ipv4 != null) {
            return isLoopbackOrRfc1918(ipv4);
        }

        if (!looksLikeIpv6Literal(candidate)) {
            return false;
        }
        try {
            InetAddress address = InetAddress.getByName(candidate);
            if (address.isLoopbackAddress()) {
                return true;
            }
            if (address instanceof Inet4Address ipv4Mapped) {
                return isLoopbackOrRfc1918(ipv4Mapped.getAddress());
            }
            return false;
        } catch (UnknownHostException ex) {
            return false;
        }
    }

    private static byte[] parseIpv4Literal(String text) {
        String[] parts = text.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) {
                return null;
            }
            int value = 0;
            for (int j = 0; j < part.length(); j++) {
                char c = part.charAt(j);
                if (c < '0' || c > '9') {
                    return null;
                }
                value = value * 10 + (c - '0');
            }
            if (value > 255) {
                return null;
            }
            bytes[i] = (byte) value;
        }
        return bytes;
    }

    private static boolean isLoopbackOrRfc1918(byte[] ipv4) {
        int b0 = ipv4[0] & 0xFF;
        int b1 = ipv4[1] & 0xFF;
        if (b0 == 127) {
            return true; // 127.0.0.0/8 loopback
        }
        if (b0 == 10) {
            return true; // 10.0.0.0/8 RFC1918
        }
        if (b0 == 172 && b1 >= 16 && b1 <= 31) {
            return true; // 172.16.0.0/12 RFC1918
        }
        return b0 == 192 && b1 == 168; // 192.168.0.0/16 RFC1918
    }

    private static boolean looksLikeIpv6Literal(String text) {
        if (text.indexOf(':') < 0) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean valid = (c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F')
                    || c == ':'
                    || c == '.';
            if (!valid) {
                return false;
            }
        }
        return true;
    }
}
