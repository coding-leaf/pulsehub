package com.pulsehub.api.api.dto;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import java.util.Locale;
import java.util.Set;

/**
 * Immutable query parameters for public plaza event listing and faceted hybrid search.
 */
public record EventQuery(
        String channelKey,
        String q,
        String sort,
        int page,
        int pageSize,
        String searchMode,
        String timeRange,
        String region,
        String source,
        String summaryStatus
) {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 50;
    public static final int MAX_QUERY_LENGTH = 80;

    private static final Set<String> VALID_SORTS = Set.of("heat", "latest", "relevance");
    private static final Set<String> VALID_SEARCH_MODES = Set.of("hybrid", "keyword");
    private static final Set<String> VALID_TIME_RANGES = Set.of("all", "24h", "7d", "30d");
    private static final Set<String> VALID_REGIONS = Set.of("all", "domestic", "overseas");
    private static final Set<String> VALID_SUMMARY_STATUSES = Set.of("all", "ready");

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
            sort = q != null ? "relevance" : "heat";
        } else {
            sort = sort.trim().toLowerCase(Locale.ROOT);
            if (!VALID_SORTS.contains(sort)) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "sort must be 'heat', 'latest', or 'relevance'");
            }
        }
        if (page < 1) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "page must be >= 1");
        }
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "page_size must be between 1 and 50");
        }
        searchMode = normalizeEnum(searchMode, "hybrid", VALID_SEARCH_MODES, "search_mode");
        timeRange = normalizeEnum(timeRange, "all", VALID_TIME_RANGES, "time_range");
        region = normalizeEnum(region, "all", VALID_REGIONS, "region");
        source = (source == null || source.isBlank()) ? null : source.trim();
        summaryStatus = normalizeEnum(summaryStatus, "all", VALID_SUMMARY_STATUSES, "summary_status");
    }

    /**
     * Backward-compatible 5-arg constructor for pre-Slice-3 callers and tests.
     */
    public EventQuery(String channelKey, String q, String sort, int page, int pageSize) {
        this(channelKey, q, sort, page, pageSize, "hybrid", "all", "all", null, "all");
    }

    public boolean hasNonDefaultFacet() {
        return q != null
                || !"all".equals(timeRange)
                || !"all".equals(region)
                || source != null
                || !"all".equals(summaryStatus)
                || !"hybrid".equals(searchMode);
    }

    private static String normalizeEnum(String raw, String defaultValue, Set<String> allowed, String field) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid " + field + ": " + raw);
        }
        return normalized;
    }
}
