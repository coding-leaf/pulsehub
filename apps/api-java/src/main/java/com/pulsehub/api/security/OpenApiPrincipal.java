package com.pulsehub.api.security;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Optional;

/**
 * Request-scoped principal resolved strictly from a validated {@code X-API-Key} credential.
 */
public record OpenApiPrincipal(
        String keyId,
        String userId,
        String workspaceId,
        String effectivePlanTier,
        List<String> scopes
) {

    public static final String REQUEST_ATTRIBUTE = "pulsehub.openapi.principal";

    public static void setCurrent(HttpServletRequest request, OpenApiPrincipal principal) {
        if (request != null && principal != null) {
            request.setAttribute(REQUEST_ATTRIBUTE, principal);
        }
    }

    public static Optional<OpenApiPrincipal> current(HttpServletRequest request) {
        if (request == null) {
            return Optional.empty();
        }
        Object attr = request.getAttribute(REQUEST_ATTRIBUTE);
        if (attr instanceof OpenApiPrincipal principal) {
            return Optional.of(principal);
        }
        return Optional.empty();
    }

    public static OpenApiPrincipal require(HttpServletRequest request) {
        return current(request)
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "api key authentication required"));
    }
}
