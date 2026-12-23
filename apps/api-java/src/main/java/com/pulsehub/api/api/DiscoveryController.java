package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.SourceDirectoryResponse;
import com.pulsehub.api.api.dto.TopicHubResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.service.DiscoveryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public read-only discovery endpoints for Source Directory and Entity/Topic Hubs.
 */
@RestController
@RequestMapping("/api/v1")
public class DiscoveryController {

    private final DiscoveryService discoveryService;

    public DiscoveryController(DiscoveryService discoveryService) {
        this.discoveryService = discoveryService;
    }

    @GetMapping("/sources/directory")
    public ApiResponse<SourceDirectoryResponse> getSourceDirectory(
            @RequestParam(name = "channel", required = false) String channel,
            @RequestParam(name = "region", required = false) String region
    ) {
        return ApiResponse.ok(discoveryService.getSourceDirectory(channel, region));
    }

    @GetMapping("/topics/{topic}")
    public ApiResponse<TopicHubResponse> getTopicHub(
            @PathVariable("topic") String topic,
            @RequestParam(name = "limit", defaultValue = "20") int limit
    ) {
        return ApiResponse.ok(discoveryService.getTopicHub(topic, limit));
    }
}
