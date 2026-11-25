package com.pulsehub.api.api.dto;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;

/**
 * Validated immutable query object for {@code GET /api/v1/notifications}.
 */
public record NotificationQuery(
        String userId,
        boolean unreadOnly,
        String radarId,
        int page,
        int pageSize
) {

    public NotificationQuery {
        if (page < 1) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "page must be >= 1");
        }
        if (pageSize < 1 || pageSize > 50) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "page_size must be between 1 and 50");
        }
        radarId = (radarId == null || radarId.isBlank()) ? null : radarId.trim();
    }
}
