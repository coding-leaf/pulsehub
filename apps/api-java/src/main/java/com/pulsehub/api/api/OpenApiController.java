package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.EventPageResponse;
import com.pulsehub.api.api.dto.EventQuery;
import com.pulsehub.api.api.dto.OpenChannelsResponse;
import com.pulsehub.api.api.dto.OpenRadarsResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.OpenApiPrincipal;
import com.pulsehub.api.security.RequireApiScope;
import com.pulsehub.api.service.ChannelService;
import com.pulsehub.api.service.EventQueryService;
import com.pulsehub.api.service.RadarWorkspaceService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Isolated read-only OpenAPI endpoints authenticated solely by {@code X-API-Key}
 * via {@link com.pulsehub.api.security.OpenApiAuthInterceptor}.
 */
@RestController
@RequestMapping("/api/v1/open")
public class OpenApiController {

    private final ChannelService channelService;
    private final EventQueryService eventQueryService;
    private final RadarWorkspaceService radarWorkspaceService;

    public OpenApiController(
            ChannelService channelService,
            EventQueryService eventQueryService,
            RadarWorkspaceService radarWorkspaceService
    ) {
        this.channelService = channelService;
        this.eventQueryService = eventQueryService;
        this.radarWorkspaceService = radarWorkspaceService;
    }

    @GetMapping("/channels")
    @RequireApiScope("channels:read")
    public ApiResponse<OpenChannelsResponse> listChannels() {
        return ApiResponse.ok(new OpenChannelsResponse(channelService.listEnabledChannels()));
    }

    @GetMapping("/events")
    @RequireApiScope("events:read")
    public ApiResponse<EventPageResponse> listEvents(
            @RequestParam(name = "channel", required = false) String channel,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        int cappedSize = size > EventQuery.MAX_PAGE_SIZE ? EventQuery.MAX_PAGE_SIZE : size;
        EventQuery query = new EventQuery(
                channel, q, null, page, cappedSize,
                "keyword", "all", "all", null, "all"
        );
        return ApiResponse.ok(eventQueryService.listEvents(query));
    }

    @GetMapping("/events/{event_id}")
    @RequireApiScope("events:read")
    public ApiResponse<EventDetailResponse> getEventDetail(@PathVariable("event_id") String eventId) {
        return ApiResponse.ok(eventQueryService.getEventDetail(eventId));
    }

    @GetMapping("/radars")
    @RequireApiScope("radars:read")
    public ApiResponse<OpenRadarsResponse> listRadars(HttpServletRequest request) {
        OpenApiPrincipal principal = OpenApiPrincipal.require(request);
        return ApiResponse.ok(new OpenRadarsResponse(radarWorkspaceService.listRadars(principal.userId())));
    }
}
