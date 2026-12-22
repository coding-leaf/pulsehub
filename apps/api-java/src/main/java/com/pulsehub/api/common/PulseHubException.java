package com.pulsehub.api.common;

/**
 * Domain/application exception carrying a structured {@link ErrorCode}.
 */
public class PulseHubException extends RuntimeException {

    private final ErrorCode errorCode;

    public PulseHubException(ErrorCode errorCode) {
        super(errorCode.getDefaultMessage());
        this.errorCode = errorCode;
    }

    public PulseHubException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public PulseHubException(ErrorCode errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
