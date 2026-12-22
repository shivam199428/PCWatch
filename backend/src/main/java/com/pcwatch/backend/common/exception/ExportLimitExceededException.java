package com.pcwatch.backend.common.exception;

public class ExportLimitExceededException extends RuntimeException {
    public ExportLimitExceededException(String message) {
        super(message);
    }
}
