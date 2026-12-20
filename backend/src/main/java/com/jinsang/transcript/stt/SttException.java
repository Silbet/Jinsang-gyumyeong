package com.jinsang.transcript.stt;

public class SttException extends RuntimeException {
    private final ErrorCode errorCode;

    public SttException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public SttException(ErrorCode errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }

    public enum ErrorCode {
        STT_NOT_CONFIGURED,
        STT_INVALID_AUDIO,
        STT_UPSTREAM_FAILED,
        STT_TIMEOUT,
        STT_EMPTY_TRANSCRIPT
    }
}
