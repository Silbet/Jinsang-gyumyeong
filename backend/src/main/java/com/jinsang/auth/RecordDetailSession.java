package com.jinsang.auth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.OptionalLong;
import org.springframework.stereotype.Component;

/** Reads the same server-side login and password revision as the existing session endpoint. */
@Component
public class RecordDetailSession {
    private final AuthService auth;

    RecordDetailSession(AuthService auth) {
        this.auth = auth;
    }

    public OptionalLong memberId(HttpServletRequest request) {
        AuthController.LoginSession login = AuthController.currentLogin(request);
        if (login == null) {
            return OptionalLong.empty();
        }
        return auth.activeUser(login.memberId())
                .filter(user -> login.passwordVersion().equals(PasswordHasher.version(user.passwordHash())))
                .map(user -> OptionalLong.of(user.id()))
                .orElseGet(OptionalLong::empty);
    }
}
