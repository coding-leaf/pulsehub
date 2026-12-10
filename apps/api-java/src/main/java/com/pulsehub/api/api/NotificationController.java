package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.NotificationItemResponse;
import com.pulsehub.api.api.dto.NotificationPageResponse;
import com.pulsehub.api.api.dto.NotificationQuery;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.notification.NotificationInboxService;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.RequireAuth;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for the in-app radar match notification inbox.
 */
@RestController
@RequestMapping("/api/v1/notifications")
@RequireAuth
public class NotificationController {

    private final NotificationInboxService inboxService;

    public NotificationController(NotificationInboxService inboxService) {
        this.inboxService = inboxService;
    }

    @GetMapping
    public ApiResponse<NotificationPageResponse> listNotifications(
            @RequestParam(name = "unread_only", defaultValue = "false") boolean unreadOnly,
            @RequestParam(name = "radar_id", required = false) String radarId,
            @RequestParam(name = "channel_scope", defaultValue = "in_app") String channelScope,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "20") int pageSize,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        NotificationQuery query = new NotificationQuery(
                user.userId(), unreadOnly, radarId, channelScope, status, page, pageSize);
        return ApiResponse.ok(inboxService.listNotifications(query));
    }

    @PostMapping("/{deliveryId}/retry")
    public ApiResponse<NotificationItemResponse> retryDelivery(
            @PathVariable("deliveryId") String deliveryId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(inboxService.retryFailedDelivery(user.userId(), deliveryId));
    }

    @PostMapping("/{deliveryId}/read")
    public ApiResponse<Void> markRead(
            @PathVariable("deliveryId") String deliveryId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        inboxService.markRead(user.userId(), deliveryId);
        return ApiResponse.ok(null);
    }

    @PostMapping("/read-all")
    public ApiResponse<Void> markAllRead(HttpServletRequest httpRequest) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        inboxService.markAllRead(user.userId());
        return ApiResponse.ok(null);
    }
}
