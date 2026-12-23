package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.ApiKeyItemDto;
import com.pulsehub.api.api.dto.ApiKeyListResponse;
import com.pulsehub.api.api.dto.CreateApiKeyRequest;
import com.pulsehub.api.api.dto.CreateApiKeyResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.ApiKeyService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated JWT control-plane endpoints for managing Scoped OpenAPI Keys.
 */
@RestController
@RequestMapping("/api/v1/developer/api-keys")
@RequireAuth
public class DeveloperApiKeyController {

    private final ApiKeyService apiKeyService;

    public DeveloperApiKeyController(ApiKeyService apiKeyService) {
        this.apiKeyService = apiKeyService;
    }

    @GetMapping
    public ApiResponse<ApiKeyListResponse> listApiKeys(@CurrentUser AuthenticatedUser user) {
        return ApiResponse.ok(apiKeyService.listApiKeys(user));
    }

    @PostMapping
    public ApiResponse<CreateApiKeyResponse> createApiKey(
            @Valid @RequestBody CreateApiKeyRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(apiKeyService.createApiKey(user, request));
    }

    @DeleteMapping("/{key_id}")
    public ApiResponse<ApiKeyItemDto> revokeApiKey(
            @PathVariable("key_id") String keyId,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(apiKeyService.revokeApiKey(user, keyId));
    }
}
