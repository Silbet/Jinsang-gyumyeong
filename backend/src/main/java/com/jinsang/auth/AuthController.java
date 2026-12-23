package com.jinsang.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
class AuthController {
    private static final String OWNER = AuthController.class.getName() + ".memberId";
    private final AuthService auth;

    AuthController(AuthService auth) {
        this.auth = auth;
    }

    record Credentials(String email, String password) {}
    record SessionView(long memberId, String email) {}
    record PasswordUpdate(String currentPassword, String newPassword) {}
    record LoginSession(long memberId, String passwordVersion) {}

    @PostMapping(path = "/members", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> signup(@RequestBody Credentials credentials, HttpServletRequest request) {
        if (!sameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        return switch (auth.signup(credentials.email(), credentials.password())) {
            case CREATED -> ResponseEntity.status(201).cacheControl(CacheControl.noStore()).build();
            case INVALID_EMAIL -> error(HttpStatus.BAD_REQUEST, "INVALID_EMAIL");
            case INVALID_PASSWORD -> error(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD");
            case DUPLICATE_EMAIL -> error(HttpStatus.CONFLICT, "DUPLICATE_EMAIL");
        };
    }

    @PostMapping(path = "/sessions", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> login(@RequestBody Credentials credentials, HttpServletRequest request) {
        if (!sameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        var authenticated = auth.login(credentials.email(), credentials.password());
        if (authenticated.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS");
        }
        var member = authenticated.get();
        startLocalSession(request, member);
        return view(member);
    }

    @GetMapping("/sessions/current")
    ResponseEntity<?> current(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute(OWNER) instanceof LoginSession owner) {
            var user = auth.activeUser(owner.memberId());
            if (user.isPresent() && owner.passwordVersion().equals(PasswordHasher.version(user.get().passwordHash()))) {
                return view(user.get());
            }
            session.invalidate();
        }
        return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
    }

    @PatchMapping(path = "/members/me/password", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> changePassword(@RequestBody PasswordUpdate update, HttpServletRequest request) {
        if (!sameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(OWNER) instanceof LoginSession owner)) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        return switch (auth.changePassword(owner.memberId(), owner.passwordVersion(),
                update.currentPassword(), update.newPassword())) {
            case CHANGED -> {
                session.invalidate();
                yield ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
            }
            case AUTH_REQUIRED -> {
                session.invalidate();
                yield error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
            }
            case WRONG_CURRENT_PASSWORD -> error(HttpStatus.BAD_REQUEST, "WRONG_CURRENT_PASSWORD");
            case INVALID_PASSWORD -> error(HttpStatus.BAD_REQUEST, "INVALID_PASSWORD");
            case SAME_PASSWORD -> error(HttpStatus.BAD_REQUEST, "SAME_PASSWORD");
        };
    }

    @DeleteMapping("/sessions/current")
    ResponseEntity<?> logout(HttpServletRequest request) {
        if (!sameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    static LoginSession currentLogin(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return sessionLogin(session);
    }

    static LoginSession sessionLogin(HttpSession session) {
        return session != null && session.getAttribute(OWNER) instanceof LoginSession login ? login : null;
    }

    static void startLocalSession(HttpServletRequest request, AppUser member) {
        HttpSession previous = request.getSession(false);
        if (previous != null) previous.invalidate();
        HttpSession session = request.getSession(true);
        session.setAttribute(OWNER, new LoginSession(member.id(), PasswordHasher.version(member.passwordHash())));
    }

    // A cross-site browser cannot add this non-simple header without an approved CORS preflight.
    // We do not enable CORS; an Origin supplied by the browser must also match the request.
    static boolean sameOriginMutation(HttpServletRequest request) {
        if (!"1".equals(request.getHeader("X-Jinsang-Request"))) {
            return false;
        }
        String fetchSite = request.getHeader("Sec-Fetch-Site");
        if (fetchSite != null && !"same-origin".equals(fetchSite) && !"none".equals(fetchSite)) {
            return false;
        }
        String origin = request.getHeader("Origin");
        if (origin == null) {
            return true;
        }
        try {
            URI parsed = URI.create(origin);
            int port = parsed.getPort() < 0 ? ("https".equals(parsed.getScheme()) ? 443 : 80) : parsed.getPort();
            return request.getScheme().equals(parsed.getScheme())
                    && request.getServerName().equalsIgnoreCase(parsed.getHost())
                    && request.getServerPort() == port
                    && parsed.getUserInfo() == null && parsed.getRawPath().isEmpty()
                    && parsed.getRawQuery() == null && parsed.getRawFragment() == null;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private ResponseEntity<SessionView> view(AppUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new SessionView(user.id(), user.email()));
    }

    private ResponseEntity<Map<String, String>> error(HttpStatus status, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("code", code));
    }
}
