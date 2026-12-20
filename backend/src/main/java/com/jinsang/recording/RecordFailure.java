package com.jinsang.recording;

import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

public class RecordFailure extends RuntimeException {
    private final int status;

    public RecordFailure(int status, String code) {
        super(code);
        this.status = status;
    }

    public static RecordFailure missing() {
        return new RecordFailure(404, "RECORD_NOT_FOUND");
    }

    @RestControllerAdvice
    static class Handler {
        @ExceptionHandler(RecordFailure.class)
        ResponseEntity<?> handle(RecordFailure error) {
            return ResponseEntity.status(error.status).cacheControl(CacheControl.noStore())
                    .body(Map.of("code", error.getMessage()));
        }

        @ExceptionHandler(MultipartException.class)
        ResponseEntity<?> invalid(MultipartException error) {
            return handle(error instanceof MaxUploadSizeExceededException
                    ? new RecordFailure(413, "AUDIO_TOO_LARGE") : new RecordFailure(400, "INVALID_UPLOAD"));
        }
    }
}
