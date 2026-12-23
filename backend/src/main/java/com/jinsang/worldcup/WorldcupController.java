package com.jinsang.worldcup;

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
@RequestMapping(path = "/api/v1/worldcup", produces = MediaType.APPLICATION_JSON_VALUE)
class WorldcupController {
    private final SessionAuth auth;
    private final WorldcupService service;

    WorldcupController(SessionAuth auth, WorldcupService service) {
        this.auth = auth;
        this.service = service;
    }

    @GetMapping("/current")
    ResponseEntity<WorldcupService.WorldcupView> current(
            @RequestParam(name = "week", required = false) String week,
            HttpServletRequest request) {
        long memberId = auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.readSeason(memberId, week));
    }

    @PostMapping(path = "/current/complete", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<WorldcupService.WorldcupView> complete(
            @RequestBody(required = false) WorldcupService.CompleteRequest body,
            HttpServletRequest request) {
        if (!auth.isSameOriginMutation(request)) {
            throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        }
        long memberId = auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.complete(memberId, body));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable() {
        return ResponseEntity.badRequest()
                .cacheControl(CacheControl.noStore())
                .body(Map.of("code", "INVALID_WORLDCUP_REQUEST"));
    }
}
