package com.example.kb.common;

public class KbException extends RuntimeException {

    private final ErrorCode code;

    public KbException(ErrorCode code) {
        this(code, code.defaultMessage());
    }

    public KbException(ErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public KbException(ErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }
}
