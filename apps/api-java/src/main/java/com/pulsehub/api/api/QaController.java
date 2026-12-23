package com.pulsehub.api.api;

import com.pulsehub.api.api.dto.QaAskRequest;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.api.dto.QaCompareRequest;
import com.pulsehub.api.api.dto.QaCompareResponse;
import com.pulsehub.api.api.dto.QaHistoryResponse;
import com.pulsehub.api.common.ApiResponse;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.CurrentUser;
import com.pulsehub.api.security.RequireAuth;
import com.pulsehub.api.service.QaService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * In-corpus cited AI Q&A endpoint restricted to authenticated users and passed events.
 */
@RestController
@RequestMapping("/api/v1/qa")
@RequireAuth
public class QaController {

    private final QaService qaService;

    public QaController(QaService qaService) {
        this.qaService = qaService;
    }

    @PostMapping("/ask")
    public ApiResponse<QaAskResponse> ask(
            @Valid @RequestBody QaAskRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(qaService.ask(user, request));
    }

    @PostMapping("/compare")
    public ApiResponse<QaCompareResponse> compare(
            @Valid @RequestBody QaCompareRequest request,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(qaService.compareEvents(user, request));
    }

    @GetMapping("/history")
    public ApiResponse<QaHistoryResponse> history(
            @RequestParam(name = "scope_type", defaultValue = "global") String scopeType,
            @RequestParam(name = "scope_id", required = false) String scopeId,
            @RequestParam(name = "limit", defaultValue = "10") int limit,
            @CurrentUser AuthenticatedUser user
    ) {
        return ApiResponse.ok(new QaHistoryResponse(qaService.listHistory(user, scopeType, scopeId, limit)));
    }
}
