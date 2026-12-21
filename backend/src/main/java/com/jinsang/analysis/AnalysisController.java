package com.jinsang.analysis;

import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/records")
class AnalysisController {
    private final SessionAuth auth;
    private final AnalysisService analysis;

    AnalysisController(SessionAuth auth, AnalysisService analysis) {
        this.auth = auth;
        this.analysis = analysis;
    }

    @PostMapping("/{recordId}/analyses")
    ResponseEntity<?> analyse(@PathVariable long recordId, HttpServletRequest request) {
        if (!auth.isSameOriginMutation(request)) throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        long owner = auth.authenticatedMemberId(request).orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        RecordFailure.requirePositiveId(recordId);
        String state = analysis.analyse(owner, recordId);
        return ResponseEntity.status("PROCESSING".equals(state) ? 202 : 200)
                .cacheControl(CacheControl.noStore()).body(Map.of("recordId", recordId, "status", state));
    }
}
