package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.AuthConfigResponse;
import com.pulsehub.api.api.dto.AuthMeResponse;
import com.pulsehub.api.api.dto.AuthTokenResponse;
import com.pulsehub.api.api.dto.ChangePasswordRequest;
import com.pulsehub.api.api.dto.LoginRequest;
import com.pulsehub.api.api.dto.LogoutRequest;
import com.pulsehub.api.api.dto.LogoutResponse;
import com.pulsehub.api.api.dto.RegisterRequest;
import com.pulsehub.api.api.dto.ResetPasswordRequest;
import com.pulsehub.api.api.dto.ResetPasswordResponse;
import com.pulsehub.api.api.dto.RssTokenResponse;
import com.pulsehub.api.api.dto.SendEmailCodeRequest;
import com.pulsehub.api.api.dto.SendEmailCodeResponse;
import com.pulsehub.api.api.dto.UpdateProfileRequest;
import com.pulsehub.api.api.dto.UserProfileResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthContext;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for auth config, email OTP verification, registration, login,
 * password reset/change, logout, profile updates, quota introspection, and RSS token rotation.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @GetMapping("/config")
    public ApiResponse<AuthConfigResponse> config() {
        return ApiResponse.ok(authService.getAuthConfig());
    }

    @PostMapping("/email-code/send")
    public ApiResponse<SendEmailCodeResponse> sendEmailCode(
            @Valid @RequestBody SendEmailCodeRequest request,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(authService.sendEmailCode(request, AuthContext.clientIp(httpRequest)));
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

    @PostMapping("/password/reset")
    public ApiResponse<ResetPasswordResponse> resetPassword(
            @Valid @RequestBody ResetPasswordRequest request,
            HttpServletRequest httpRequest
    ) {
        return ApiResponse.ok(authService.resetPassword(request, AuthContext.clientIp(httpRequest)));
    }

    @PostMapping("/password/change")
    @RequireAuth
    public ApiResponse<AuthTokenResponse> changePassword(
            @Valid @RequestBody ChangePasswordRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(authService.changePassword(user, request));
    }

    @PostMapping("/logout")
    @RequireAuth
    public ApiResponse<LogoutResponse> logout(
            @RequestBody(required = false) LogoutRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(authService.logout(user, request));
    }

    @PatchMapping("/profile")
    @RequireAuth
    public ApiResponse<UserProfileResponse> updateProfile(
            @Valid @RequestBody UpdateProfileRequest request,
            HttpServletRequest httpRequest
    ) {
        AuthenticatedUser user = AuthContext.requireUser(httpRequest);
        return ApiResponse.ok(authService.updateProfile(user, request));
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
