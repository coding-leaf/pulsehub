package com.pulsehub.api.security;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;

/**
 * Request-scoped accessor for the authenticated principal bound by {@link AuthInterceptor}
 * and client IP extraction for rate limiting.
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
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            String firstHop = comma > 0 ? forwarded.substring(0, comma) : forwarded;
            if (!firstHop.isBlank()) {
                return firstHop.trim();
            }
        }
        String remoteAddr = request.getRemoteAddr();
        return (remoteAddr == null || remoteAddr.isBlank()) ? "unknown" : remoteAddr;
    }
}
