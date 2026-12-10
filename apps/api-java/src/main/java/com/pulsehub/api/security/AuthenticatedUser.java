package com.pulsehub.api.security;

import java.time.Instant;

/**
 * Immutable authenticated user principal extracted from a validated JWT.
 */
public record AuthenticatedUser(
        String userId,
        String email,
        String role,
        String planTier,
        long tokenVersion,
        String tokenId,
        Instant expiresAt
) {

    public AuthenticatedUser {
        tokenVersion = tokenVersion > 0L ? tokenVersion : 1L;
        tokenId = tokenId != null ? tokenId : "";
    }

    public AuthenticatedUser(String userId, String email, String role, String planTier) {
        this(userId, email, role, planTier, 1L, "", null);
    }

    public AuthenticatedUser(String userId, String email, String role, String planTier, long tokenVersion) {
        this(userId, email, role, planTier, tokenVersion, "", null);
    }

    public boolean isAdmin() {
        return "admin".equalsIgnoreCase(role);
    }
}
