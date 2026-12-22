package com.pcwatch.backend.common.exception;

public class CommandExpiredException extends RuntimeException {
    private final String errorCode;

    public CommandExpiredException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
