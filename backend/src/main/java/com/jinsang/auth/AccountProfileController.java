package com.jinsang.auth;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/members/me", produces = MediaType.APPLICATION_JSON_VALUE)
class AccountProfileController {
    private static final int TOTAL_DEX_COUNT = 32;

    private final SessionAuth sessionAuth;
    private final AuthService authService;
    private final SocialAccounts socialAccounts;
    private final JdbcTemplate jdbc;

    AccountProfileController(SessionAuth sessionAuth, AuthService authService,
                             SocialAccounts socialAccounts, JdbcTemplate jdbc) {
        this.sessionAuth = sessionAuth;
        this.authService = authService;
        this.socialAccounts = socialAccounts;
        this.jdbc = jdbc;
    }

    record AccountProfile(long memberId, String email, boolean hasPassword, Instant createdAt,
                          List<String> linkedProviders, int recordCount, int completedAnalysisCount,
                          int unlockedDexCount, int totalDexCount, int worldcupCount) {}

    @GetMapping
    ResponseEntity<?> profile(HttpServletRequest request) {
        var memberId = sessionAuth.authenticatedMemberId(request);
        if (memberId.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        var user = authService.activeUser(memberId.get());
        if (user.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        AppUser member = user.get();
        long id = member.id();
        List<String> linked = socialAccounts.linkedProviders(id);
        Instant createdAt = queryCreatedAt(id);
        int recordCount = safeCount(
                "SELECT COUNT(*) FROM analysis_session WHERE owner_id = ? AND status NOT IN ('RECEIVING', 'DELETING')",
                id);
        int completedCount = safeCount(
                "SELECT COUNT(*) FROM analysis_session WHERE owner_id = ? AND status = 'COMPLETED'", id);
        int unlockedDexCount = safeCount("SELECT COUNT(*) FROM behavior_dex_unlock WHERE member_id = ?", id);
        int worldcupCount = safeCount("SELECT COUNT(*) FROM worldcup_entry WHERE member_id = ?", id);

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new AccountProfile(
                        id,
                        member.email(),
                        member.email() != null,
                        createdAt,
                        linked,
                        recordCount,
                        completedCount,
                        unlockedDexCount,
                        TOTAL_DEX_COUNT,
                        worldcupCount));
    }

    @DeleteMapping("/social/{provider}")
    ResponseEntity<?> unlinkSocial(@PathVariable String provider, HttpServletRequest request) {
        if (!AuthController.sameOriginMutation(request)) {
            return error(HttpStatus.FORBIDDEN, "REQUEST_ORIGIN_REJECTED");
        }
        var login = AuthController.currentLogin(request);
        if (login == null) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        return switch (socialAccounts.unlink(provider, login)) {
            case UNLINKED -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
            case AUTH_REQUIRED -> error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
            case NOT_LINKED -> error(HttpStatus.NOT_FOUND, "SOCIAL_NOT_LINKED");
            case LAST_LOGIN_METHOD -> error(HttpStatus.CONFLICT, "LAST_LOGIN_METHOD");
        };
    }

    private Instant queryCreatedAt(long memberId) {
        try {
            return jdbc.query("SELECT created_at FROM app_user WHERE id = ?", (rs, n) -> {
                LocalDateTime ts = rs.getObject("created_at", LocalDateTime.class);
                return ts == null ? null : ts.toInstant(ZoneOffset.UTC);
            }, memberId).stream().findFirst().orElse(null);
        } catch (DataAccessException ignored) {
            return null;
        }
    }

    private int safeCount(String sql, long memberId) {
        try {
            Integer count = jdbc.queryForObject(sql, Integer.class, memberId);
            return count == null ? 0 : count;
        } catch (DataAccessException ignored) {
            return 0;
        }
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("code", code));
    }
}
