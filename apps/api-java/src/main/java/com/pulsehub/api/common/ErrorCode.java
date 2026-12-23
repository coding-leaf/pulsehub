package com.pulsehub.api.common;

import org.springframework.http.HttpStatus;

/**
 * Unified API business error codes aligned with contracts/openapi-skeleton.yaml.
 */
public enum ErrorCode {
    OK(0, HttpStatus.OK, "ok"),
    BAD_REQUEST(40001, HttpStatus.BAD_REQUEST, "invalid request"),
    NO_PASSED_EVENTS(40005, HttpStatus.BAD_REQUEST, "no passed events available for analysis"),
    CONTENT_MODERATION_BLOCKED(40006, HttpStatus.BAD_REQUEST, "内容包含受限或违规词汇，请修改后重试"),
    RADAR_RULE_EMPTY(40007, HttpStatus.BAD_REQUEST, "请至少填写关注对象、补充关键词或关注方向中的一项"),
    UNAUTHORIZED(40101, HttpStatus.UNAUTHORIZED, "unauthorized"),
    FORBIDDEN(40301, HttpStatus.FORBIDDEN, "forbidden"),
    QUOTA_EXCEEDED(40302, HttpStatus.FORBIDDEN, "quota exceeded"),
    SAFETY_BLOCKED(40303, HttpStatus.FORBIDDEN, "blocked by safety policy"),
    NOT_FOUND(40401, HttpStatus.NOT_FOUND, "resource not found"),
    EVENT_NOT_FOUND(40401, HttpStatus.NOT_FOUND, "event not found or unavailable"),
    RATE_LIMITED(42901, HttpStatus.TOO_MANY_REQUESTS, "rate limit exceeded"),
    INTERNAL_ERROR(50001, HttpStatus.INTERNAL_SERVER_ERROR, "internal server error"),
    AI_RPC_ERROR(50201, HttpStatus.BAD_GATEWAY, "ai service returned an error"),
    DEPENDENCY_UNAVAILABLE(50301, HttpStatus.SERVICE_UNAVAILABLE, "dependency unavailable"),
    AI_BUDGET_EXCEEDED(50302, HttpStatus.SERVICE_UNAVAILABLE, "daily ai budget limit reached"),
    AI_TIMEOUT(50401, HttpStatus.GATEWAY_TIMEOUT, "AI 分析耗时较长，请稍后重试");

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
