package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.RadarPatchRequest;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.api.dto.RadarUpsertRequest;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.RadarService;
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
 * REST CRUD endpoints for personal topic radar rules.
 */
@RestController
@RequestMapping("/api/v1/radars")
@RequireAuth
public class RadarController {

    private final RadarService radarService;

    public RadarController(RadarService radarService) {
        this.radarService = radarService;
    }

    @GetMapping
    public ApiResponse<List<RadarResponse>> listRadars(HttpServletRequest httpRequest) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(radarService.listRadars(user.userId()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<RadarResponse> createRadar(
            @Valid @RequestBody RadarUpsertRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(radarService.createRadar(user, request));
    }

    @PatchMapping("/{radarId}")
    public ApiResponse<RadarResponse> updateRadar(
            @PathVariable("radarId") String radarId,
            @Valid @RequestBody RadarPatchRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(radarService.updateRadar(user.userId(), radarId, request));
    }

    @DeleteMapping("/{radarId}")
    public ApiResponse<Void> deleteRadar(
            @PathVariable("radarId") String radarId,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        radarService.deleteRadar(user.userId(), radarId);
        return ApiResponse.ok(null);
    }
}
