package com.pulsehub.api.ratelimit;

/**
 * Outcome of an atomic sliding-window rate limit check with response-header metadata.
 */
public record RateLimitResult(
        boolean allowed,
        int limit,
        int remaining,
        long resetEpochSeconds
) {
}
