package com.pcwatch.backend.common.exception;

public class ElevationRequiredException extends RuntimeException {
    private final String errorCode;

    public ElevationRequiredException(String message) {
        this("MFA_ELEVATION_REQUIRED", message);
    }

    public ElevationRequiredException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
