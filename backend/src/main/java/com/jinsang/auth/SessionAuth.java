package com.jinsang.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 다른 도메인 컨트롤러가 기존 세션 인증과 동일 출처 검증을 재사용하기 위한 공개 진입점.
 */
@Component
public class SessionAuth {
    private final AuthService authService;

    public SessionAuth(AuthService authService) {
        this.authService = authService;
    }

    public Optional<Long> authenticatedMemberId(HttpServletRequest request) {
        AuthController.LoginSession login = AuthController.currentLogin(request);
        if (login == null) {
            return Optional.empty();
        }
        Optional<AppUser> user = authService.activeUser(login.memberId());
        if (user.isPresent()
                && login.passwordVersion().equals(PasswordHasher.version(user.get().passwordHash()))) {
            // 다른 탭에서 계정이 바뀌면 이전 화면의 녹음을 새 회원에게 보내지 않는다.
            String expected = request.getHeader("X-Jinsang-Member");
            if (expected != null && !expected.equals(Long.toString(login.memberId()))) {
                return Optional.empty();
            }
            return Optional.of(user.get().id());
        }
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return Optional.empty();
    }

    public boolean isSameOriginMutation(HttpServletRequest request) {
        return AuthController.sameOriginMutation(request);
    }
}
