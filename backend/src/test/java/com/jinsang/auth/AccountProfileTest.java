package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.testing.IsolatedTestDatabase;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountProfileTest {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SocialAccounts socialAccounts;
    @Autowired private PasswordHasher hasher;

    @DynamicPropertySource
    static void configureH2(DynamicPropertyRegistry registry) {
        IsolatedTestDatabase.pin(registry,
                "jdbc:h2:mem:jinsang_account_profile_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", "public", "classpath:db/migration", "none");
    }

    @BeforeEach
    void createTables() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS app_user (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    email VARCHAR(254) UNIQUE,
                    password_hash VARCHAR(255) NOT NULL,
                    status VARCHAR(16) NOT NULL,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS social_identity (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    provider VARCHAR(16) NOT NULL,
                    subject VARCHAR(255) NOT NULL,
                    member_id BIGINT NOT NULL REFERENCES app_user(id),
                    UNIQUE (provider, subject),
                    UNIQUE (member_id, provider)
                )
                """);
    }

    @Test
    void enforcesModernPasswordPolicyWhileAllowingLegacyLongPasswordLogin() throws Exception {
        assertThat(AuthService.validPassword("Abcdef12")).isTrue();
        assertThat(AuthService.validPassword("a" + "1".repeat(31))).isTrue();
        assertThat(AuthService.validPassword("a" + "1".repeat(32))).isFalse();
        assertThat(AuthService.validPassword("abc 12345")).isFalse();
        assertThat(AuthService.validPassword("abc1234")).isFalse();
        assertThat(AuthService.validPassword("abcdefgh")).isFalse();
        assertThat(AuthService.validPassword("12345678")).isFalse();

        String email = "pw-" + UUID.randomUUID() + "@example.invalid";
        mvc.perform(post("/api/v1/members")
                        .header("X-Jinsang-Request", "1")
                        .header("Origin", "http://localhost")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", "a" + "1".repeat(32)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PASSWORD"));

        mvc.perform(post("/api/v1/members")
                        .header("X-Jinsang-Request", "1")
                        .header("Origin", "http://localhost")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", "pass word1"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PASSWORD"));

        // 기존에 60자 비밀번호로 가입된 계정은 로그인할 수 있어야 함 (하위 호환성)
        String legacyPassword = "Legacy7-" + "x".repeat(52);
        jdbc.update("INSERT INTO app_user (email, password_hash, status) VALUES (?, ?, 'ACTIVE')",
                email, hasher.encode(legacyPassword));
        mvc.perform(post("/api/v1/sessions")
                        .header("X-Jinsang-Request", "1")
                        .header("Origin", "http://localhost")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", legacyPassword))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email));
    }

    @Test
    void returnsAccountProfileAndEnforcesSafeSocialUnlinkRules() throws Exception {
        mvc.perform(get("/api/v1/members/me")).andExpect(status().isUnauthorized());

        String email = "acct-" + UUID.randomUUID() + "@example.invalid";
        String password = "SafePass7-" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/members")
                        .header("X-Jinsang-Request", "1")
                        .header("Origin", "http://localhost")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isCreated());
        var loginRes = mvc.perform(post("/api/v1/sessions")
                        .header("X-Jinsang-Request", "1")
                        .header("Origin", "http://localhost")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        MockHttpSession session = (MockHttpSession) loginRes.getRequest().getSession(false);
        long memberId = json.readTree(loginRes.getResponse().getContentAsString()).get("memberId").asLong();

        jdbc.update("INSERT INTO social_identity (provider, subject, member_id) VALUES (?, ?, ?)",
                "google", "sub-" + UUID.randomUUID(), memberId);

        mvc.perform(get("/api/v1/members/me").session(session))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.memberId").value(memberId))
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.hasPassword").value(true))
                .andExpect(jsonPath("$.linkedProviders[0]").value("google"))
                .andExpect(jsonPath("$.totalDexCount").value(32));

        // 교차 출처/헤더 누락 차단
        mvc.perform(delete("/api/v1/members/me/social/google").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REQUEST_ORIGIN_REJECTED"));

        // 미연결 제공자 해제 -> 404
        mvc.perform(delete("/api/v1/members/me/social/kakao")
                        .session(session)
                        .header("X-Jinsang-Request", "1")
                        .header("Origin", "http://localhost"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SOCIAL_NOT_LINKED"));

        // 이메일 계정이 있으므로 소셜 연결 해제 가능 -> 204
        mvc.perform(delete("/api/v1/members/me/social/google")
                        .session(session)
                        .header("X-Jinsang-Request", "1")
                        .header("Origin", "http://localhost"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/members/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.linkedProviders").isEmpty());

        // 소셜 전용 계정은 유일한 로그인 수단 해제 차단 -> 409 LAST_LOGIN_METHOD
        AppUser socialOnly = socialAccounts.signInOrCreate("kakao", "only-" + UUID.randomUUID()).orElseThrow();
        var req = new MockHttpServletRequest();
        AuthController.startLocalSession(req, socialOnly);
        MockHttpSession socialSession = (MockHttpSession) req.getSession(false);

        mvc.perform(get("/api/v1/members/me").session(socialSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasPassword").value(false))
                .andExpect(jsonPath("$.linkedProviders[0]").value("kakao"));

        mvc.perform(delete("/api/v1/members/me/social/kakao")
                        .session(socialSession)
                        .header("X-Jinsang-Request", "1")
                        .header("Origin", "http://localhost"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LAST_LOGIN_METHOD"));
    }
}
