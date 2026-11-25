package com.pulsehub.api.ratelimit;

import java.time.Duration;

/**
 * Immutable sliding-window rate limit policy descriptor.
 */
public record RateLimitPolicy(
        String scope,
        int limit,
        Duration window
) {
}
