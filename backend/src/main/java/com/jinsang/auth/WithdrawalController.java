package com.jinsang.auth;

import com.jinsang.recording.RecordFailure;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class WithdrawalController {
    private final WithdrawalService service;

    WithdrawalController(WithdrawalService service) {
        this.service = service;
    }

    record Confirmation(long memberId, String confirmation, String currentPassword) {}

    @DeleteMapping(path = "/api/v1/members/me", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> withdraw(HttpServletRequest request, @RequestBody Confirmation body) {
        if (!AuthController.sameOriginMutation(request)) throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        var login = AuthController.currentLogin(request);
        if (login == null || login.memberId() != body.memberId()) throw new RecordFailure(401, "AUTH_REQUIRED");
        if (!"회원 탈퇴".equals(body.confirmation())) throw new RecordFailure(400, "CONFIRM_WITHDRAWAL");
        var session = request.getSession(false);
        service.withdraw(login, body.currentPassword(), session.getCreationTime());
        try {
            session.invalidate();
        } catch (IllegalStateException alreadyLoggedOut) {
            // 다른 탭에서 이미 종료한 세션이다.
        }
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
