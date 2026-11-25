package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AuthMeResponse;
import com.pulsehub.api.api.dto.AuthTokenResponse;
import com.pulsehub.api.api.dto.LoginRequest;
import com.pulsehub.api.api.dto.RegisterRequest;
import com.pulsehub.api.api.dto.RssTokenResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for user registration, login, profile/quota introspection, and RSS token rotation.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AuthTokenResponse> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(authService.register(request, AuthContext.clientIp(httpRequest)));
    }

    @PostMapping("/login")
    public ApiResponse<AuthTokenResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(authService.login(request, AuthContext.clientIp(httpRequest)));
    }

    @GetMapping("/me")
    @RequireAuth
    public ApiResponse<AuthMeResponse> me(HttpServletRequest httpRequest) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(authService.getCurrentUser(user));
    }

    @PostMapping("/rss-token/rotate")
    @RequireAuth
    public ApiResponse<RssTokenResponse> rotateRssToken(HttpServletRequest httpRequest) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(authService.rotateRssToken(user.userId()));
    }
}
