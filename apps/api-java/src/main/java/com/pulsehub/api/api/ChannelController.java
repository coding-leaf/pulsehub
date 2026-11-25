package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.ChannelResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.service.ChannelService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public REST endpoint for enabled compliance channels.
 */
@RestController
@RequestMapping("/api/v1/channels")
public class ChannelController {

    private final ChannelService channelService;

    public ChannelController(ChannelService channelService) {
        this.channelService = channelService;
    }

    @GetMapping
    public ApiResponse<List<ChannelResponse>> listChannels() {
        return ApiResponse.ok(channelService.listEnabledChannels());
    }
}
