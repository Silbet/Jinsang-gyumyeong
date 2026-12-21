package com.jinsang.analysis;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/records")
class AnalysisController {
    private static final int MAX_BODY_BYTES = 256;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    private final SessionAuth auth;
    private final AnalysisService analysis;

    private record AnalysisRequest(Integer versionNo) {}

    AnalysisController(SessionAuth auth, AnalysisService analysis) {
        this.auth = auth;
        this.analysis = analysis;
    }

    @PostMapping("/{recordId}/analyses")
    ResponseEntity<?> analyse(@PathVariable String recordId, HttpServletRequest request) {
        if (!auth.isSameOriginMutation(request)) throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        long owner = auth.authenticatedMemberId(request).orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        long id = RecordFailure.parseRecordId(recordId);
        int versionNo = parseVersionNo(request);
        String state = analysis.analyse(owner, id, versionNo);
        return ResponseEntity.status("PROCESSING".equals(state) ? 202 : 200)
                .cacheControl(CacheControl.noStore()).body(Map.of("recordId", id, "status", state));
    }

    private static int parseVersionNo(HttpServletRequest request) {
        String contentType = request.getContentType();
        if (contentType == null) throw invalidRequest();
        try {
            if (!MediaType.APPLICATION_JSON.isCompatibleWith(MediaType.parseMediaType(contentType))) {
                throw invalidRequest();
            }
        } catch (InvalidMediaTypeException ex) {
            throw invalidRequest();
        }
        try {
            byte[] raw = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (raw.length == 0 || raw.length > MAX_BODY_BYTES) throw invalidRequest();
            AnalysisRequest body = JSON.readValue(raw, AnalysisRequest.class);
            if (body == null || body.versionNo() == null || body.versionNo() < 1 || body.versionNo() > 3) {
                throw invalidRequest();
            }
            return body.versionNo();
        } catch (IOException ex) {
            throw invalidRequest();
        }
    }

    private static RecordFailure invalidRequest() {
        return new RecordFailure(400, "INVALID_REQUEST");
    }
}
