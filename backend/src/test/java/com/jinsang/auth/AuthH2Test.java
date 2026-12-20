package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jinsang.testing.IsolatedTestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "jg.auth.reset.base-url=http://example.invalid")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthH2Test extends AuthContract {
    @Autowired MockMvc resetMvc;
    @Autowired SocialAccounts socialAccounts;
    @Autowired PasswordHasher hasher;
    @DynamicPropertySource
    static void configureH2(DynamicPropertyRegistry registry) {
        IsolatedTestDatabase.pin(registry,
                "jdbc:h2:mem:jinsang_auth_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", "public", "classpath:db/migration", "none");
    }

    @Test
    void unconfiguredDeliveryDoesNotBlockNormalAuthEvenWithAnUnusedInvalidUrl() throws Exception {
        resetMvc.perform(post("/api/v1/password-resets").header("X-Jinsang-Request", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"fixture@example.invalid\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RESET_DELIVERY_UNAVAILABLE"));
    }

    @Test
    void socialSignupCreatesOnlyOneMemberPerIdentityWithoutUsingEmail() throws Exception {
        String subject = "fixture-" + java.util.UUID.randomUUID();
        long before = jdbc.queryForObject("SELECT COUNT(*) FROM app_user", Long.class);
        var first = socialAccounts.signInOrCreate("google", subject).orElseThrow();
        var again = socialAccounts.signInOrCreate("google", subject).orElseThrow();
        var other = socialAccounts.signInOrCreate("kakao", subject).orElseThrow();
        var third = socialAccounts.signInOrCreate("naver", subject).orElseThrow();
        assertThat(again.id()).isEqualTo(first.id());
        assertThat(java.util.Set.of(first.id(), other.id(), third.id())).hasSize(3);
        assertThat(first.email()).isNull();
        assertThat(hasher.matches("guessed-password-123", first.passwordHash())).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user", Long.class)).isEqualTo(before + 3);

        var request = new org.springframework.mock.web.MockHttpServletRequest();
        AuthController.startLocalSession(request, first);
        resetMvc.perform(get("/api/v1/sessions/current")
                        .session((org.springframework.mock.web.MockHttpSession) request.getSession(false)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memberId").value(first.id()))
                .andExpect(jsonPath("$.email").value(nullValue()));

        jdbc.update("UPDATE app_user SET status = 'DELETING' WHERE id = ?", first.id());
        assertThat(socialAccounts.signInOrCreate("google", subject)).isEmpty();
        assertThat(socialAccounts.signInOrCreate("untrusted", subject)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user", Long.class)).isEqualTo(before + 3);
    }

    @BeforeEach
    void createSyntheticTable() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS app_user (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    email VARCHAR(254) UNIQUE,
                    password_hash VARCHAR(255) NOT NULL,
                    status VARCHAR(16) NOT NULL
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
}
