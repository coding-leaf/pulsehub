package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.ChannelDigestNowResponse;
import com.pulsehub.api.api.dto.ChannelTestResponse;
import com.pulsehub.api.api.dto.NotificationChannelCreateRequest;
import com.pulsehub.api.api.dto.NotificationChannelPatchRequest;
import com.pulsehub.api.api.dto.NotificationChannelResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.notification.ChannelDigestSchedulerService;
import com.pulsehub.api.notification.NotificationChannelService;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for managing per-user notification channels (Feishu, DingTalk, WeCom, Email, in_app).
 */
@RestController
@RequestMapping("/api/v1/notification-channels")
@RequireAuth
public class NotificationChannelController {

    private final NotificationChannelService channelService;
    private final ChannelDigestSchedulerService channelDigestSchedulerService;

    @Autowired
    public NotificationChannelController(
            NotificationChannelService channelService,
            ObjectProvider<ChannelDigestSchedulerService> channelDigestSchedulerServiceProvider
    ) {
        this.channelService = channelService;
        this.channelDigestSchedulerService = channelDigestSchedulerServiceProvider != null
                ? channelDigestSchedulerServiceProvider.getIfAvailable()
                : null;
    }

    public NotificationChannelController(NotificationChannelService channelService) {
        this.channelService = channelService;
        this.channelDigestSchedulerService = null;
    }

    @GetMapping
    public ApiResponse<List<NotificationChannelResponse>> listChannels(@CurrentUser AuthenticatedUser user) {
        return ApiResponse.ok(channelService.listChannels(user.userId()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<NotificationChannelResponse> createChannel(
            @Valid @RequestBody NotificationChannelCreateRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(channelService.createChannel(user.userId(), request));
    }

    @PatchMapping("/{channelConfigId}")
    public ApiResponse<NotificationChannelResponse> updateChannel(
            @PathVariable("channelConfigId") String channelConfigId,
            @Valid @RequestBody NotificationChannelPatchRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(channelService.updateChannel(user.userId(), channelConfigId, request));
    }

    @DeleteMapping("/{channelConfigId}")
    public ApiResponse<Void> deleteChannel(
            @PathVariable("channelConfigId") String channelConfigId,
            @CurrentUser AuthenticatedUser user
    ) {
        channelService.deleteChannel(user.userId(), channelConfigId);
        return ApiResponse.ok(null);
    }

    @PostMapping("/{channelConfigId}/test")
    public ApiResponse<ChannelTestResponse> testChannel(
            @PathVariable("channelConfigId") String channelConfigId,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(channelService.testChannel(user, channelConfigId));
    }

    @PostMapping("/{channelConfigId}/digest-now")
    public ApiResponse<ChannelDigestNowResponse> sendDigestNow(
            @PathVariable("channelConfigId") String channelConfigId,
            @CurrentUser AuthenticatedUser user
    ) {
        if (channelDigestSchedulerService == null) {
            throw new PulseHubException(ErrorCode.INTERNAL_ERROR, "channel digest scheduler unavailable");
        }
        return ApiResponse.ok(channelDigestSchedulerService.sendDigestNow(user, channelConfigId));
    }
}
