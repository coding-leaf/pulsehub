package com.pulsehub.api.common;

import org.springframework.http.HttpStatus;

/**
 * Unified API business error codes aligned with contracts/openapi-skeleton.yaml.
 */
public enum ErrorCode {
    OK(0, HttpStatus.OK, "ok"),
    BAD_REQUEST(40001, HttpStatus.BAD_REQUEST, "invalid request"),
    UNAUTHORIZED(40101, HttpStatus.UNAUTHORIZED, "unauthorized"),
    FORBIDDEN(40301, HttpStatus.FORBIDDEN, "forbidden"),
    QUOTA_EXCEEDED(40302, HttpStatus.FORBIDDEN, "quota exceeded"),
    SAFETY_BLOCKED(40303, HttpStatus.FORBIDDEN, "blocked by safety policy"),
    NOT_FOUND(40401, HttpStatus.NOT_FOUND, "resource not found"),
    EVENT_NOT_FOUND(40401, HttpStatus.NOT_FOUND, "event not found or unavailable"),
    RATE_LIMITED(42901, HttpStatus.TOO_MANY_REQUESTS, "rate limit exceeded"),
    INTERNAL_ERROR(50001, HttpStatus.INTERNAL_SERVER_ERROR, "internal server error"),
    DEPENDENCY_UNAVAILABLE(50301, HttpStatus.SERVICE_UNAVAILABLE, "dependency unavailable");

    private final int code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;

    ErrorCode(int code, HttpStatus httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public int getCode() {
        return code;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
