package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.EventTrendResponse;
import com.pulsehub.api.api.dto.TrendOverviewResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.service.TrendQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public read-only REST endpoints for zero-LLM trend overview and per-event heat time-series.
 */
@RestController
@RequestMapping("/api/v1")
public class TrendController {

    private final TrendQueryService trendQueryService;

    public TrendController(TrendQueryService trendQueryService) {
        this.trendQueryService = trendQueryService;
    }

    @GetMapping("/trends/overview")
    public ApiResponse<TrendOverviewResponse> getTrendsOverview(
            @RequestParam(name = "channel_key", required = false) String channelKey,
            @RequestParam(name = "days", defaultValue = "7") int days
    ) {
        return ApiResponse.ok(trendQueryService.getOverview(channelKey, days));
    }

    @GetMapping("/events/{eventId}/trend")
    public ApiResponse<EventTrendResponse> getEventTrend(
            @PathVariable("eventId") String eventId,
            @RequestParam(name = "days", defaultValue = "7") int days
    ) {
        return ApiResponse.ok(trendQueryService.getEventTrend(eventId, days));
    }
}
