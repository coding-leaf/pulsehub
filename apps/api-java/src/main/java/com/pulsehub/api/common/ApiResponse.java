package com.pulsehub.api.common;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

/**
 * Unified REST response envelope shared across all /api/v1 endpoints.
 */
public record ApiResponse<T>(
        int code,
        String message,
        T data,
        @JsonProperty("trace_id") String traceId,
        Instant timestamp
) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(
                ErrorCode.OK.getCode(),
                ErrorCode.OK.getDefaultMessage(),
                data,
                TraceContext.resolve(null),
                Instant.now()
        );
    }

    public static <T> ApiResponse<T> error(ErrorCode errorCode, String message) {
        String resolvedMessage = (message == null || message.isBlank())
                ? errorCode.getDefaultMessage()
                : message;
        return new ApiResponse<>(
                errorCode.getCode(),
                resolvedMessage,
                null,
                TraceContext.resolve(null),
                Instant.now()
        );
    }
}
