package com.jinsang.auth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/password-resets", produces = MediaType.APPLICATION_JSON_VALUE)
class PasswordResetController {
    private final PasswordResetService resets;

    PasswordResetController(PasswordResetService resets) {
        this.resets = resets;
    }

    record ResetRequest(String email) {}
    record ResetCompletion(String token, String newPassword) {}

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> request(@RequestBody ResetRequest body, HttpServletRequest request) {
        if (!AuthController.sameOriginMutation(request)) return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        if (!resets.available()) return error(HttpStatus.SERVICE_UNAVAILABLE, "RESET_DELIVERY_UNAVAILABLE");
        if (!resets.enqueue(body.email(), request.getRemoteAddr())) return error(HttpStatus.TOO_MANY_REQUESTS, "RESET_TRY_LATER");
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping(path = "/complete", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> complete(@RequestBody ResetCompletion body, HttpServletRequest request) {
        if (!AuthController.sameOriginMutation(request)) return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        return switch (resets.reset(body.token(), body.newPassword())) {
            case CHANGED -> {
                var session = request.getSession(false);
                if (session != null) session.invalidate();
                yield ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
            }
            case INVALID_LINK -> error(HttpStatus.BAD_REQUEST, "INVALID_RESET_LINK");
            case INVALID_PASSWORD -> error(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD");
        };
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("code", code));
    }
}
