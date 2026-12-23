package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.RadarDigestArchiveResponse;
import com.pulsehub.api.api.dto.RadarDigestDeliverResponse;
import com.pulsehub.api.api.dto.RadarDigestRequest;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.api.dto.RadarPatchRequest;
import com.pulsehub.api.api.dto.RadarPreviewRequest;
import com.pulsehub.api.api.dto.RadarPreviewResponse;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.api.dto.RadarTemplateListResponse;
import com.pulsehub.api.api.dto.RadarTrackFromEventResponse;
import com.pulsehub.api.api.dto.RadarUpsertRequest;
import com.pulsehub.api.api.dto.RadarWorkspaceResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.RadarPreviewService;
import com.pulsehub.api.service.RadarService;
import com.pulsehub.api.service.RadarWorkspaceService;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST CRUD and workspace endpoints for personal topic radar rules.
 */
@RestController
@RequestMapping("/api/v1/radars")
@RequireAuth
public class RadarController {

    private final RadarService radarService;
    private final RadarWorkspaceService radarWorkspaceService;
    private final RadarPreviewService radarPreviewService;

    @Autowired
    public RadarController(
            RadarService radarService,
            RadarWorkspaceService radarWorkspaceService,
            ObjectProvider<RadarPreviewService> radarPreviewServiceProvider
    ) {
        this(
                radarService,
                radarWorkspaceService,
                radarPreviewServiceProvider != null ? radarPreviewServiceProvider.getIfAvailable() : null
        );
    }

    public RadarController(RadarService radarService, RadarWorkspaceService radarWorkspaceService) {
        this(radarService, radarWorkspaceService, (RadarPreviewService) null);
    }

    public RadarController(
            RadarService radarService,
            RadarWorkspaceService radarWorkspaceService,
            RadarPreviewService radarPreviewService
    ) {
        this.radarService = radarService;
        this.radarWorkspaceService = radarWorkspaceService;
        this.radarPreviewService = radarPreviewService;
    }

    @GetMapping("/templates")
    public ApiResponse<RadarTemplateListResponse> listTemplates() {
        RadarPreviewService svc = radarPreviewService != null
                ? radarPreviewService
                : new RadarPreviewService((org.springframework.data.mongodb.core.MongoTemplate) null, null);
        return ApiResponse.ok(svc.listTemplates());
    }

    @PostMapping("/preview")
    public ApiResponse<RadarPreviewResponse> previewRadar(
            @Valid @RequestBody(required = false) RadarPreviewRequest request
    ) {
        RadarPreviewService svc = radarPreviewService != null
                ? radarPreviewService
                : new RadarPreviewService((org.springframework.data.mongodb.core.MongoTemplate) null, null);
        return ApiResponse.ok(svc.preview(request));
    }

    @GetMapping
    public ApiResponse<List<RadarResponse>> listRadars(@CurrentUser AuthenticatedUser user) {
        return ApiResponse.ok(radarWorkspaceService.listRadars(user.userId()));
    }

    @PostMapping("/from-event/{eventId}")
    public ApiResponse<RadarTrackFromEventResponse> trackFromEvent(
            @PathVariable("eventId") String eventId,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(radarWorkspaceService.trackFromEvent(user, eventId));
    }

    @GetMapping("/{radarId}/workspace")
    public ApiResponse<RadarWorkspaceResponse> getWorkspace(
            @PathVariable("radarId") String radarId,
            @RequestParam(name = "limit", defaultValue = "30") int limit,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(radarWorkspaceService.getWorkspace(user, radarId, limit));
    }

    @PostMapping("/{radarId}/mark-viewed")
    public ApiResponse<Void> markViewed(
            @PathVariable("radarId") String radarId,
            @CurrentUser AuthenticatedUser user
    ) {
        radarWorkspaceService.markViewed(user, radarId);
        return ApiResponse.ok(null);
    }

    @GetMapping("/{radarId}/digests")
    public ApiResponse<RadarDigestArchiveResponse> listDigestArchive(
            @PathVariable("radarId") String radarId,
            @RequestParam(name = "limit", defaultValue = "20") int limit,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(radarWorkspaceService.listDigestArchive(user, radarId, limit));
    }

    @PostMapping("/{radarId}/digest")
    public ApiResponse<RadarDigestResponse> generateDigest(
            @PathVariable("radarId") String radarId,
            @RequestBody(required = false) RadarDigestRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        boolean force = request != null && request.isForce();
        return ApiResponse.ok(radarWorkspaceService.generateDigest(user, radarId, force));
    }

    @PostMapping("/{radarId}/digest/deliver")
    public ApiResponse<RadarDigestDeliverResponse> deliverDigest(
            @PathVariable("radarId") String radarId,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(radarWorkspaceService.deliverDigestForUser(user, radarId));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<RadarResponse> createRadar(
            @Valid @RequestBody RadarUpsertRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(radarService.createRadar(user, request));
    }

    @PatchMapping("/{radarId}")
    public ApiResponse<RadarResponse> updateRadar(
            @PathVariable("radarId") String radarId,
            @Valid @RequestBody RadarPatchRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(radarService.updateRadar(user.userId(), radarId, request));
    }

    @DeleteMapping("/{radarId}")
    public ApiResponse<Void> deleteRadar(
            @PathVariable("radarId") String radarId,
            @CurrentUser AuthenticatedUser user
    ) {
        radarService.deleteRadar(user.userId(), radarId);
        return ApiResponse.ok(null);
    }
}
