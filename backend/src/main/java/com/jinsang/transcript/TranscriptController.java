package com.jinsang.transcript;

import com.jinsang.auth.SessionAuth;
import com.jinsang.transcript.stt.SttException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestController
@RequestMapping(path = "/api/v1/records", produces = MediaType.APPLICATION_JSON_VALUE)
public class TranscriptController {
    private final SessionAuth sessionAuth;
    private final TranscriptService transcriptService;

    public TranscriptController(SessionAuth sessionAuth, TranscriptService transcriptService) {
        this.sessionAuth = sessionAuth;
        this.transcriptService = transcriptService;
    }

    @PostMapping(path = "/{recordId}/stt", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> transcribe(@PathVariable long recordId,
                                        @RequestParam("audio") MultipartFile audio,
                                        HttpServletRequest request) {
        if (!sessionAuth.isSameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        Optional<Long> ownerId = sessionAuth.authenticatedMemberId(request);
        if (ownerId.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        if (audio == null || audio.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "EMPTY_AUDIO");
        }
        byte[] audioBytes;
        try {
            audioBytes = audio.getBytes();
        } catch (IOException ex) {
            return error(HttpStatus.BAD_REQUEST, "UNREADABLE_AUDIO");
        }
        TranscriptResponse response = transcriptService.transcribeAndStore(
                ownerId.get(), recordId, audioBytes, audio.getContentType());
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(response);
    }

    @GetMapping("/{recordId}/transcript")
    public ResponseEntity<?> getTranscript(@PathVariable long recordId, HttpServletRequest request) {
        Optional<Long> ownerId = sessionAuth.authenticatedMemberId(request);
        if (ownerId.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        TranscriptResponse response = transcriptService.getLatestTranscript(ownerId.get(), recordId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(response);
    }

    @PutMapping(path = "/{recordId}/roles", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> assignRoles(@PathVariable long recordId,
                                         @RequestBody AssignRolesRequest body,
                                         HttpServletRequest request) {
        if (!sessionAuth.isSameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        Optional<Long> ownerId = sessionAuth.authenticatedMemberId(request);
        if (ownerId.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        TranscriptResponse response = transcriptService.assignRoles(ownerId.get(), recordId, body);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(response);
    }

    @PutMapping(path = "/{recordId}/transcript/review", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> confirmReview(@PathVariable long recordId,
                                           @RequestBody ReviewTranscriptRequest body,
                                           HttpServletRequest request) {
        if (!sessionAuth.isSameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        Optional<Long> ownerId = sessionAuth.authenticatedMemberId(request);
        if (ownerId.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        TranscriptResponse response = transcriptService.confirmReview(ownerId.get(), recordId, body);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(response);
    }

    @ExceptionHandler(TranscriptDomainException.class)
    ResponseEntity<Map<String, String>> handleDomainException(TranscriptDomainException ex) {
        return error(ex.status(), ex.code());
    }

    @ExceptionHandler(SttException.class)
    ResponseEntity<Map<String, String>> handleSttException(SttException ex) {
        HttpStatus status = switch (ex.errorCode()) {
            case STT_NOT_CONFIGURED -> HttpStatus.SERVICE_UNAVAILABLE;
            case STT_INVALID_AUDIO -> HttpStatus.BAD_REQUEST;
            case STT_EMPTY_TRANSCRIPT -> HttpStatus.UNPROCESSABLE_ENTITY;
            case STT_TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            case STT_UPSTREAM_FAILED -> HttpStatus.BAD_GATEWAY;
        };
        return error(status, ex.errorCode().name());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MissingServletRequestPartException.class})
    ResponseEntity<Map<String, String>> handleBadRequest() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
    }

    private ResponseEntity<Map<String, String>> error(HttpStatus status, String code) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(Map.of("code", code));
    }
}
