package com.pulsehub.api.api.dto;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;

/**
 * Immutable query parameters for public plaza event listing.
 */
public record EventQuery(
        String channelKey,
        String q,
        String sort,
        int page,
        int pageSize
) {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 50;
    public static final int MAX_QUERY_LENGTH = 80;

    public EventQuery {
        channelKey = (channelKey == null || channelKey.isBlank()) ? null : channelKey.trim();
        if (q == null || q.isBlank()) {
            q = null;
        } else {
            q = q.trim();
            if (q.length() > MAX_QUERY_LENGTH) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "q must not exceed 80 characters");
            }
        }
        if (sort == null || sort.isBlank()) {
            sort = "heat";
        } else if (!"heat".equals(sort) && !"latest".equals(sort)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "sort must be 'heat' or 'latest'");
        }
        if (page < 1) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "page must be >= 1");
        }
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "page_size must be between 1 and 50");
        }
    }
}
