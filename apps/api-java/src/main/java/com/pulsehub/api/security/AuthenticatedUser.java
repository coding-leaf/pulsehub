package com.pulsehub.api.security;

/**
 * Immutable authenticated user principal extracted from a validated JWT.
 */
public record AuthenticatedUser(
        String userId,
        String email,
        String role,
        String planTier
) {

    public boolean isAdmin() {
        return "admin".equalsIgnoreCase(role);
    }
}
