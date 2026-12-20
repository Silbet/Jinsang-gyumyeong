package com.jinsang.recording;

import com.jinsang.auth.SessionAuth;
import com.jinsang.history.HistorySearchService;
import com.jinsang.history.HistorySearchService.AuthenticatedOwner;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartHttpServletRequest;

@RestController
@RequestMapping("/api/v1/records")
class RecordingController {
    private final SessionAuth auth;
    private final RecordingService recordings;
    private final OriginalAudioStorage storage;
    private final HistorySearchService history;

    RecordingController(SessionAuth auth, RecordingService recordings, OriginalAudioStorage storage,
                        HistorySearchService history) {
        this.auth = auth;
        this.recordings = recordings;
        this.storage = storage;
        this.history = history;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<?> upload(MultipartHttpServletRequest request) throws IOException {
        long owner = owner(request);
        if (request.getQueryString() != null || !request.getParameterMap().keySet().equals(Set.of("recordedAt", "sttConsent"))
                || request.getParameterValues("recordedAt").length != 1
                || request.getParameterValues("sttConsent").length != 1
                || !"true".equals(request.getParameter("sttConsent"))
                || !request.getFileMap().keySet().equals(Set.of("audio")) || request.getFiles("audio").size() != 1
                || Collections.list(request.getHeaders("Idempotency-Key")).size() != 1) {
            throw new RecordFailure(400, "INVALID_UPLOAD");
        }
        var payload = RecordingUpload.read(request.getHeader("Idempotency-Key"),
                request.getParameter("recordedAt"), request.getFile("audio"));
        var receipt = recordings.store(owner, payload);
        return ResponseEntity.status(receipt.created() ? 201 : 200).cacheControl(CacheControl.noStore())
                .body(Map.of("recordId", receipt.recordId(), "status", receipt.status()));
    }

    @GetMapping
    ResponseEntity<?> list(@RequestParam(required = false) Long before, HttpServletRequest request) {
        var page = history.recent(new AuthenticatedOwner(owner(request)), before);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(page);
    }

    @GetMapping("/{recordId}/audio")
    ResponseEntity<?> audio(@PathVariable long recordId, @RequestParam(defaultValue = "false") boolean download,
                            HttpServletRequest request) {
        var file = storage.forMember(owner(request), recordId);
        String extension = switch (file.contentType()) {
            case "audio/mp4" -> "m4a";
            case "audio/ogg" -> "ogg";
            case "audio/webm" -> "webm";
            default -> throw new RecordFailure(415, "UNSUPPORTED_AUDIO");
        };
        var disposition = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename("recording-" + recordId + "." + extension).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .contentType(MediaType.parseMediaType(file.contentType())).body(new ByteArrayResource(file.bytes()));
    }

    @DeleteMapping("/{recordId}/audio")
    ResponseEntity<?> deleteAudio(@PathVariable long recordId, HttpServletRequest request) {
        recordings.delete(owner(request), recordId, true);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @DeleteMapping("/{recordId}")
    ResponseEntity<?> deleteRecord(@PathVariable long recordId, HttpServletRequest request) {
        recordings.delete(owner(request), recordId, false);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private long owner(HttpServletRequest request) {
        if (!Set.of("GET", "HEAD").contains(request.getMethod()) && !auth.isSameOriginMutation(request)) {
            throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        }
        return auth.authenticatedMemberId(request).orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
    }
}
