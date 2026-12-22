package com.jinsang.recording;

import com.jinsang.auth.SessionAuth;
import com.jinsang.history.HistorySearchService;
import com.jinsang.history.HistorySearchService.AuthenticatedOwner;
import com.jinsang.history.HistorySearchService.Filters;
import com.jinsang.history.HistorySearchService.Status;
import com.jinsang.history.HistorySearchService.Verdict;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.HttpStatus;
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
    @org.springframework.beans.factory.annotation.Value("${jg.audio.verify:false}")
    private boolean verifyAudio;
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
        if (verifyAudio) AudioCheck.verify(payload.bytes(), payload.mime());
        var receipt = recordings.store(owner, payload);
        return ResponseEntity.status(receipt.created() ? 201 : 200).cacheControl(CacheControl.noStore())
                .body(Map.of("recordId", receipt.recordId(), "status", receipt.status()));
    }

    @GetMapping
    ResponseEntity<?> list(HttpServletRequest request) {
        long memberId = owner(request);
        String before = singleParam(request, "before", "INVALID_CURSOR");
        Long cursor = before == null ? null : RecordFailure.parsePositiveId(before, "INVALID_CURSOR");
        Filters filters = parseFilters(request);
        var page = history.recent(new AuthenticatedOwner(memberId), filters, cursor);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(page);
    }

    private static Filters parseFilters(HttpServletRequest request) {
        String rawFrom = singleParam(request, "from", "INVALID_FILTER");
        String rawUntil = singleParam(request, "until", "INVALID_FILTER");
        String rawStatus = singleParam(request, "status", "INVALID_FILTER");
        String rawVerdict = singleParam(request, "verdict", "INVALID_FILTER");
        try {
            Instant from = parseUtcInstant(rawFrom);
            Instant until = parseUtcInstant(rawUntil);
            Status status = rawStatus == null ? null : Status.valueOf(rawStatus);
            Verdict verdict = rawVerdict == null ? null : Verdict.valueOf(rawVerdict);
            return new Filters(from, until, status, verdict);
        } catch (IllegalArgumentException | DateTimeParseException ex) {
            throw new RecordFailure(400, "INVALID_FILTER");
        }
    }

    private static String singleParam(HttpServletRequest request, String name, String errorCode) {
        String[] values = request.getParameterValues(name);
        if (values == null) {
            return null;
        }
        if (values.length != 1 || values[0] == null || values[0].isBlank()) {
            throw new RecordFailure(400, errorCode);
        }
        return values[0];
    }

    private static Instant parseUtcInstant(String raw) {
        if (raw == null) {
            return null;
        }
        if (!raw.endsWith("Z")) {
            throw new RecordFailure(400, "INVALID_FILTER");
        }
        return Instant.parse(raw);
    }

    @GetMapping("/{recordId}/audio")
    ResponseEntity<?> audio(@PathVariable String recordId, @RequestParam(defaultValue = "false") boolean download,
                            HttpServletRequest request, HttpServletResponse response) throws IOException {
        long memberId = owner(request);
        long id = RecordFailure.parseRecordId(recordId);
        var file = storage.forMember(memberId, id);
        String extension = switch (file.contentType()) {
            case "audio/mpeg" -> "mp3";
            case "audio/wav" -> "wav";
            case "audio/mp4" -> "m4a";
            case "audio/aac" -> "aac";
            case "audio/ogg" -> "ogg";
            case "audio/webm" -> "webm";
            default -> throw new RecordFailure(415, "UNSUPPORTED_AUDIO");
        };
        var disposition = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename("recording-" + id + "." + extension).build();
        long total = file.length();
        MediaType mediaType = MediaType.parseMediaType(file.contentType());
        String rangeHeader = download ? null : request.getHeader(HttpHeaders.RANGE);
        long start = 0;
        long end = total - 1;
        boolean partial = false;
        if (rangeHeader != null && !rangeHeader.isBlank()) {
            List<HttpRange> ranges;
            try {
                ranges = HttpRange.parseRanges(rangeHeader);
            } catch (IllegalArgumentException ex) {
                return unsatisfiableRange(total);
            }
            if (ranges.size() == 1) {
                start = ranges.get(0).getRangeStart(total);
                end = ranges.get(0).getRangeEnd(total);
                if (start < 0 || start >= total || end < start) return unsatisfiableRange(total);
                partial = true;
            }
        }
        // 매 조각마다 소유권을 다시 확인하고 느린 클라이언트 대기 중에는 DB 연결을 반납한다.
        final int chunkSize = 1024 * 1024;
        boolean head = "HEAD".equals(request.getMethod());
        long length = end - start + 1;
        byte[] first = head ? null : storage.read(memberId, id, file, start, Math.min(chunkSize, length));
        response.setStatus(partial ? 206 : 200);
        if (partial) response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + total);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, disposition.toString());
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Cross-Origin-Resource-Policy", "same-origin");
        response.setContentLengthLong(length);
        response.setContentType(mediaType.toString());
        if (!head) {
            var out = response.getOutputStream();
            out.write(first);
            for (long pos = start + first.length; pos <= end; pos += chunkSize) {
                out.write(storage.read(memberId, id, file, pos, Math.min(chunkSize, end - pos + 1)));
            }
        }
        return null;
    }

    @DeleteMapping("/{recordId}/audio")
    ResponseEntity<?> deleteAudio(@PathVariable String recordId, HttpServletRequest request) {
        long memberId = owner(request);
        long id = RecordFailure.parseRecordId(recordId);
        recordings.delete(memberId, id, true);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @DeleteMapping("/{recordId}")
    ResponseEntity<?> deleteRecord(@PathVariable String recordId, HttpServletRequest request) {
        long memberId = owner(request);
        long id = RecordFailure.parseRecordId(recordId);
        recordings.delete(memberId, id, false);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private static ResponseEntity<Void> unsatisfiableRange(long total) {
        return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_RANGE, "bytes */" + total)
                .build();
    }

    private long owner(HttpServletRequest request) {
        if (!Set.of("GET", "HEAD").contains(request.getMethod()) && !auth.isSameOriginMutation(request)) {
            throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        }
        return auth.authenticatedMemberId(request).orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
    }
}
