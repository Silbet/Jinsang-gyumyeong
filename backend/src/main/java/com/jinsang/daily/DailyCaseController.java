package com.jinsang.daily;

import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/daily-cases", produces = MediaType.APPLICATION_JSON_VALUE)
class DailyCaseController {
    private final SessionAuth auth;
    private final DailyCaseService dailyCases;

    DailyCaseController(SessionAuth auth, DailyCaseService dailyCases) {
        this.auth = auth;
        this.dailyCases = dailyCases;
    }

    @GetMapping("/today")
    ResponseEntity<DailyCaseService.DailyCaseView> today(
            @RequestParam(name = "date", required = false) String date,
            HttpServletRequest request) {
        long memberId = auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(dailyCases.readCase(memberId, date));
    }

    @PostMapping(path = "/today/votes", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DailyCaseService.DailyCaseView> vote(
            @RequestBody(required = false) DailyCaseService.VoteRequest body,
            HttpServletRequest request) {
        if (!auth.isSameOriginMutation(request)) {
            throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        }
        long memberId = auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(dailyCases.vote(memberId, body));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable() {
        return ResponseEntity.badRequest()
                .cacheControl(CacheControl.noStore())
                .body(Map.of("code", "INVALID_CASE_REQUEST"));
    }
}
