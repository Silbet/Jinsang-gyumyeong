package com.jinsang.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/social")
class SocialFlow {
    static final String AUTH_PATH = "/api/oauth2/authorization";
    static final String CALLBACK_PATH = "/api/login/oauth2/code";
    private static final String PENDING = SocialFlow.class.getName() + ".pending";
    private static final String BOUND = SocialFlow.class.getName() + ".bound";
    private static final String OUTCOME = SocialFlow.class.getName() + ".outcome";
    private final SocialProviders providers;
    private final SocialAccounts accounts;

    SocialFlow(SocialProviders providers, SocialAccounts accounts) {
        this.providers = providers;
        this.accounts = accounts;
    }

    record Start(String mode, String password) {}
    record Intent(String provider, AuthController.LoginSession owner, Instant expires) {}
    record Bound(Intent intent, String state) {}

    @GetMapping("/providers")
    ResponseEntity<Map<String, Boolean>> status(HttpServletRequest request) {
        boolean sameHost = providers.requestMatches(request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                "google", sameHost && providers.findByRegistrationId("google") != null,
                "kakao", sameHost && providers.findByRegistrationId("kakao") != null,
                "naver", sameHost && providers.findByRegistrationId("naver") != null));
    }

    @GetMapping("/result")
    ResponseEntity<Map<String, String>> result(HttpServletRequest request) {
        var session = request.getSession(false);
        Object value = session == null ? null : session.getAttribute(OUTCOME);
        if (session != null) session.removeAttribute(OUTCOME);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("result", value instanceof String result ? result : ""));
    }

    @PostMapping(path = "/{provider}/start", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> start(@PathVariable String provider, @RequestBody Start body, HttpServletRequest request) {
        if (!AuthController.sameOriginMutation(request)) return error(403, "REQUEST_ORIGIN_REJECTED");
        if (!providers.requestMatches(request) || providers.findByRegistrationId(provider) == null) {
            return error(503, "SOCIAL_UNAVAILABLE");
        }
        var owner = AuthController.currentLogin(request);
        if ("link".equals(body.mode())) {
            if (owner == null) return error(401, "AUTH_REQUIRED");
            if (accounts.confirmLocalPassword(owner, body.password()).isEmpty()) {
                return error(400, "WRONG_CURRENT_PASSWORD");
            }
        } else if (!"login".equals(body.mode()) || owner != null) {
            return error(400, "SOCIAL_STATE_MISMATCH");
        }
        request.getSession(true).setAttribute(PENDING, new Intent(provider, owner, Instant.now().plusSeconds(300)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("next", AUTH_PATH + "/" + provider));
    }

    Intent startIntent(HttpServletRequest request, String provider) {
        var session = request.getSession(false);
        if (!providers.requestMatches(request) || session == null) return null;
        Object value = session.getAttribute(PENDING);
        if (!(value instanceof Intent intent) || !intent.provider().equals(provider)
                || !intent.expires().isAfter(Instant.now())) return null;
        session.removeAttribute(PENDING);
        return intent;
    }

    void bind(HttpServletRequest request, Intent intent, String state) {
        request.getSession(false).setAttribute(BOUND, new Bound(intent, state));
    }

    void finish(HttpServletRequest request, HttpServletResponse response, Authentication authentication) throws IOException {
        var session = request.getSession(false);
        var value = session == null ? null : session.getAttribute(BOUND);
        if (session != null) session.removeAttribute(BOUND);
        if (!providers.requestMatches(request) || !(value instanceof Bound bound)
                || !(authentication instanceof OAuth2AuthenticationToken token)
                || !bound.state().equals(request.getParameter("state"))
                || !bound.intent().expires().isAfter(Instant.now())
                || !bound.intent().provider().equals(token.getAuthorizedClientRegistrationId())) {
            redirect(request, response, "failed");
            return;
        }
        var intent = bound.intent();
        String subject;
        if ("naver".equals(intent.provider())) {
            subject = token.getPrincipal().getName();
        } else if (token.getPrincipal() instanceof OidcUser oidc) {
            subject = oidc.getSubject();
        } else {
            redirect(request, response, "failed");
            return;
        }
        var current = AuthController.currentLogin(request);
        if (intent.owner() != null) {
            boolean linked = false;
            if (intent.owner().equals(current)) {
                try {
                    linked = accounts.link(intent.provider(), subject, current);
                } catch (DataIntegrityViolationException exception) {
                    // Competing attempts never overwrite the existing owner or expose provider identifiers.
                }
            }
            redirect(request, response, linked ? "linked" : "link-conflict");
        } else if (current == null) {
            java.util.Optional<AppUser> member;
            try {
                member = accounts.signInOrCreate(intent.provider(), subject);
            } catch (DataIntegrityViolationException concurrentCreation) {
                // The failed transaction (including its member insert) has already rolled back.
                member = accounts.findLinked(intent.provider(), subject);
            }
            if (member.isPresent()) {
                AuthController.startLocalSession(request, member.get());
                redirect(request, response, "signed-in");
            } else {
                redirect(request, response, "failed");
            }
        } else {
            redirect(request, response, "failed");
        }
    }

    void redirect(HttpServletRequest request, HttpServletResponse response, String result) throws IOException {
        var session = request.getSession(false);
        if (session != null && providers.requestMatches(request)) session.setAttribute(OUTCOME, result);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.sendRedirect("/?social=return");
    }

    private ResponseEntity<Map<String, String>> error(int status, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("code", code));
    }
}
