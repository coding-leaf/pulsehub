package com.pulsehub.api.api.dto;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import java.util.Locale;
import java.util.Set;

/**
 * Validated immutable query object for {@code GET /api/v1/notifications}.
 */
public record NotificationQuery(
        String userId,
        boolean unreadOnly,
        String radarId,
        String channelScope,
        String status,
        int page,
        int pageSize
) {

    private static final Set<String> VALID_CHANNEL_SCOPES = Set.of("in_app", "external", "all");

    public NotificationQuery {
        if (page < 1) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "page must be >= 1");
        }
        if (pageSize < 1 || pageSize > 50) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "page_size must be between 1 and 50");
        }
        radarId = (radarId == null || radarId.isBlank()) ? null : radarId.trim();
        channelScope = (channelScope == null || channelScope.isBlank())
                ? "in_app"
                : channelScope.trim().toLowerCase(Locale.ROOT);
        if (!VALID_CHANNEL_SCOPES.contains(channelScope)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "channel_scope must be one of: in_app, external, all");
        }
        status = (status == null || status.isBlank()) ? null : status.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Backward-compatible 5-arg constructor for pre-Slice-10 callers and tests.
     */
    public NotificationQuery(
            String userId,
            boolean unreadOnly,
            String radarId,
            int page,
            int pageSize
    ) {
        this(userId, unreadOnly, radarId, "in_app", null, page, pageSize);
    }
}
