package com.jinsang.transcript;

import com.jinsang.auth.SessionAuth;
import com.jinsang.transcript.TranscriptService.SupplementOutcome;
import com.jinsang.transcript.TranscriptService.TranscribeOutcome;
import com.jinsang.transcript.stt.SttException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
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
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/records", produces = MediaType.APPLICATION_JSON_VALUE)
public class TranscriptController {
    private final SessionAuth sessionAuth;
    private final TranscriptService transcriptService;

    public TranscriptController(SessionAuth sessionAuth, TranscriptService transcriptService) {
        this.sessionAuth = sessionAuth;
        this.transcriptService = transcriptService;
    }

    @PostMapping("/{recordId}/stt")
    public ResponseEntity<?> transcribe(@PathVariable String recordId, HttpServletRequest request) {
        if (!sessionAuth.isSameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        Optional<Long> ownerId = sessionAuth.authenticatedMemberId(request);
        if (ownerId.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        Optional<Long> parsedId = parseRecordId(recordId);
        if (parsedId.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_RECORD_ID");
        }
        TranscribeOutcome outcome = transcriptService.transcribeAndStore(ownerId.get(), parsedId.get());
        HttpStatus status = outcome.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(outcome.transcript());
    }

    @GetMapping("/{recordId}/transcript")
    public ResponseEntity<?> getTranscript(@PathVariable String recordId, HttpServletRequest request) {
        Optional<Long> ownerId = sessionAuth.authenticatedMemberId(request);
        if (ownerId.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        Optional<Long> parsedId = parseRecordId(recordId);
        if (parsedId.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_RECORD_ID");
        }
        TranscriptResponse response = transcriptService.getLatestTranscript(ownerId.get(), parsedId.get());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(response);
    }

    @PutMapping(path = "/{recordId}/roles", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> assignRoles(@PathVariable String recordId,
                                         @RequestBody AssignRolesRequest body,
                                         HttpServletRequest request) {
        if (!sessionAuth.isSameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        Optional<Long> ownerId = sessionAuth.authenticatedMemberId(request);
        if (ownerId.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        Optional<Long> parsedId = parseRecordId(recordId);
        if (parsedId.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_RECORD_ID");
        }
        TranscriptResponse response = transcriptService.assignRoles(ownerId.get(), parsedId.get(), body);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(response);
    }

    @PutMapping(path = "/{recordId}/transcript/review", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> confirmReview(@PathVariable String recordId,
                                           @RequestBody ReviewTranscriptRequest body,
                                           HttpServletRequest request) {
        if (!sessionAuth.isSameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        Optional<Long> ownerId = sessionAuth.authenticatedMemberId(request);
        if (ownerId.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        Optional<Long> parsedId = parseRecordId(recordId);
        if (parsedId.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_RECORD_ID");
        }
        TranscriptResponse response = transcriptService.confirmReview(ownerId.get(), parsedId.get(), body);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(response);
    }

    @PostMapping(path = "/{recordId}/supplements", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> supplement(@PathVariable String recordId,
                                        @RequestBody SupplementTranscriptRequest body,
                                        HttpServletRequest request) {
        if (!sessionAuth.isSameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        Optional<Long> ownerId = sessionAuth.authenticatedMemberId(request);
        if (ownerId.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        Optional<Long> parsedId = parseRecordId(recordId);
        if (parsedId.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_RECORD_ID");
        }
        List<String> keys = Collections.list(request.getHeaders("Idempotency-Key"));
        if (keys.size() != 1) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        SupplementOutcome outcome = transcriptService.createSupplement(
                ownerId.get(), parsedId.get(), keys.get(0), body);
        HttpStatus status = outcome.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(outcome.transcript());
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

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> handleBadRequest() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
    }

    private static Optional<Long> parseRecordId(String raw) {
        if (raw == null || raw.isEmpty()) {
            return Optional.empty();
        }
        try {
            long id = Long.parseLong(raw);
            return id >= 1 && Long.toString(id).equals(raw) ? Optional.of(id) : Optional.empty();
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    private ResponseEntity<Map<String, String>> error(HttpStatus status, String code) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(Map.of("code", code));
    }
}
