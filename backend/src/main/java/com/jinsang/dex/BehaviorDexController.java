package com.jinsang.dex;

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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/behavior-dex", produces = MediaType.APPLICATION_JSON_VALUE)
class BehaviorDexController {
    private final SessionAuth auth;
    private final BehaviorDexService service;

    BehaviorDexController(SessionAuth auth, BehaviorDexService service) {
        this.auth = auth;
        this.service = service;
    }

    @GetMapping
    ResponseEntity<BehaviorDexService.DexView> list(HttpServletRequest request) {
        long memberId = auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.readDex(memberId));
    }

    @PostMapping(path = "/{code}/quiz", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<BehaviorDexService.QuizSubmitResponse> submitQuiz(
            @PathVariable String code,
            @RequestBody(required = false) BehaviorDexService.QuizSubmitRequest body,
            HttpServletRequest request) {
        if (!auth.isSameOriginMutation(request)) {
            throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        }
        long memberId = auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.submitQuiz(memberId, code, body));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable() {
        return ResponseEntity.badRequest()
                .cacheControl(CacheControl.noStore())
                .body(Map.of("code", "INVALID_DEX_REQUEST"));
    }
}
