package com.pulsehub.api.security;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Stateless Bearer JWT authentication and RBAC role enforcement interceptor.
 * Resolves valid Bearer tokens opportunistically on public endpoints (e.g. export.md)
 * and enforces 40101 / 40301 on endpoints annotated with {@link RequireAuth}.
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    private static final String BEARER_PREFIX = "Bearer ";

    private final ObjectProvider<JwtTokenProvider> jwtTokenProviderProvider;

    public AuthInterceptor(ObjectProvider<JwtTokenProvider> jwtTokenProviderProvider) {
        this.jwtTokenProviderProvider = jwtTokenProviderProvider;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        JwtTokenProvider jwtTokenProvider = jwtTokenProviderProvider.getIfAvailable();
        Optional<String> bearerToken = extractBearerToken(request);
        RequireAuth requireAuth = resolveRequireAuth(handlerMethod);

        if (requireAuth == null) {
            if (jwtTokenProvider != null) {
                bearerToken.flatMap(jwtTokenProvider::tryVerifyToken)
                        .ifPresent(user -> AuthContext.setCurrentUser(request, user));
            }
            return true;
        }

        if (jwtTokenProvider == null) {
            throw new PulseHubException(ErrorCode.UNAUTHORIZED, "authentication provider unavailable");
        }
        String token = bearerToken.orElseThrow(
                () -> new PulseHubException(ErrorCode.UNAUTHORIZED, "missing bearer token")
        );
        AuthenticatedUser user = jwtTokenProvider.verifyToken(token);
        String[] requiredRoles = requireAuth.roles();
        if (requiredRoles.length > 0 && !hasAnyRole(user, requiredRoles)) {
            throw new PulseHubException(ErrorCode.FORBIDDEN, "insufficient role permissions");
        }
        AuthContext.setCurrentUser(request, user);
        return true;
    }

    private static RequireAuth resolveRequireAuth(HandlerMethod handlerMethod) {
        RequireAuth onMethod = handlerMethod.getMethodAnnotation(RequireAuth.class);
        if (onMethod != null) {
            return onMethod;
        }
        return handlerMethod.getBeanType().getAnnotation(RequireAuth.class);
    }

    private static Optional<String> extractBearerToken(HttpServletRequest request) {
        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || authHeader.isBlank()) {
            return Optional.empty();
        }
        if (authHeader.length() <= BEARER_PREFIX.length()
                || !authHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return Optional.empty();
        }
        String token = authHeader.substring(BEARER_PREFIX.length()).trim();
        return token.isEmpty() ? Optional.empty() : Optional.of(token);
    }

    private static boolean hasAnyRole(AuthenticatedUser user, String[] requiredRoles) {
        return Arrays.stream(requiredRoles)
                .anyMatch(role -> role != null && role.equalsIgnoreCase(user.role()));
    }
}
