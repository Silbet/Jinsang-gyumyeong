package com.jinsang.laundry;

import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/tone-laundry", produces = MediaType.APPLICATION_JSON_VALUE)
class ToneLaundryController {
    private final SessionAuth auth;
    private final ToneLaundryService service;

    ToneLaundryController(SessionAuth auth, ToneLaundryService service) {
        this.auth = auth;
        this.service = service;
    }

    @PostMapping(path = "/rewrite", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ToneLaundryService.ToneRewriteResponse> rewrite(
            @RequestBody(required = false) ToneLaundryService.ToneRewriteRequest body,
            HttpServletRequest request) {
        if (!auth.isSameOriginMutation(request)) {
            throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        }
        auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.rewrite(body));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable() {
        return ResponseEntity.badRequest()
                .cacheControl(CacheControl.noStore())
                .body(Map.of("code", "INVALID_TONE_INPUT"));
    }
}
