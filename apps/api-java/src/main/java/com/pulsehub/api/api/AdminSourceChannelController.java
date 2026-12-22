package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AdminChannelCreateRequest;
import com.pulsehub.api.api.dto.AdminChannelItem;
import com.pulsehub.api.api.dto.AdminChannelPatchRequest;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminSourceCreateRequest;
import com.pulsehub.api.api.dto.AdminSourceDeletePayload;
import com.pulsehub.api.api.dto.AdminSourceItem;
import com.pulsehub.api.api.dto.AdminSourcePatchRequest;
import com.pulsehub.api.api.dto.AdminSourceTestPayload;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AdminSourceChannelService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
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
 * Admin source and channel management endpoints protected by RBAC {@code role == "admin"}.
 */
@RestController
@RequestMapping("/api/v1/admin")
@RequireAuth(roles = {"admin"})
public class AdminSourceChannelController {

    private final AdminSourceChannelService adminSourceChannelService;

    public AdminSourceChannelController(AdminSourceChannelService adminSourceChannelService) {
        this.adminSourceChannelService = adminSourceChannelService;
    }

    @GetMapping("/sources")
    public ApiResponse<List<AdminSourceItem>> listSources() {
        return ApiResponse.ok(adminSourceChannelService.listSources());
    }

    @PostMapping("/sources")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AdminSourceItem> createSource(
            @Valid @RequestBody AdminSourceCreateRequest request,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(adminSourceChannelService.createSource(request, admin, AuthContext.clientIp(httpRequest)));
    }

    @PatchMapping("/sources/{sourceId}")
    public ApiResponse<AdminSourceItem> updateSource(
            @PathVariable("sourceId") String sourceId,
            @Valid @RequestBody AdminSourcePatchRequest request,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(adminSourceChannelService.updateSource(
                sourceId,
                request,
                admin,
                AuthContext.clientIp(httpRequest)
        ));
    }

    @DeleteMapping("/sources/{sourceId}")
    public ApiResponse<AdminSourceDeletePayload> deleteSource(
            @PathVariable("sourceId") String sourceId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(adminSourceChannelService.deleteSource(sourceId, admin, AuthContext.clientIp(httpRequest)));
    }

    @PostMapping("/sources/{sourceId}/test")
    public ApiResponse<AdminSourceTestPayload> testSource(
            @PathVariable("sourceId") String sourceId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(adminSourceChannelService.testSource(sourceId, admin, AuthContext.clientIp(httpRequest)));
    }

    @PostMapping("/sources/{sourceId}/reset-circuit")
    public ApiResponse<AdminOpsCommandPayload> resetSourceCircuit(
            @PathVariable("sourceId") String sourceId,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(adminSourceChannelService.resetSourceCircuit(
                sourceId,
                admin,
                AuthContext.clientIp(httpRequest)
        ));
    }

    @GetMapping("/channels")
    public ApiResponse<List<AdminChannelItem>> listChannels() {
        return ApiResponse.ok(adminSourceChannelService.listChannels());
    }

    @PostMapping("/channels")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AdminChannelItem> createChannel(
            @Valid @RequestBody AdminChannelCreateRequest request,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(adminSourceChannelService.createChannel(request, admin, AuthContext.clientIp(httpRequest)));
    }

    @PatchMapping("/channels/{channelKey}")
    public ApiResponse<AdminChannelItem> updateChannel(
            @PathVariable("channelKey") String channelKey,
            @Valid @RequestBody AdminChannelPatchRequest request,
            @CurrentUser AuthenticatedUser admin,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(adminSourceChannelService.updateChannel(
                channelKey,
                request,
                admin,
                AuthContext.clientIp(httpRequest)
        ));
    }
}
