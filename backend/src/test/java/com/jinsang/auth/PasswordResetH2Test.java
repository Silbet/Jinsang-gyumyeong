package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.testing.IsolatedTestDatabase;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = "jg.auth.reset.base-url=http://127.0.0.1:5173")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PasswordResetH2Test {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired FixtureMailbox mail;
    @Autowired PasswordResetService resets;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        IsolatedTestDatabase.pin(registry, "jdbc:h2:mem:jinsang_reset_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", "public", "classpath:db/migration", "none");
    }

    @TestConfiguration
    static class Config {
        @Bean FixtureMailbox resetDelivery() {
            return new FixtureMailbox();
        }
    }

    record Message(String email, String link) {}

    static final class FixtureMailbox implements PasswordResetDelivery {
        private final LinkedBlockingQueue<Message> messages = new LinkedBlockingQueue<>();

        private final Set<String> failAddresses = ConcurrentHashMap.newKeySet();
        private final LinkedBlockingQueue<String> failed = new LinkedBlockingQueue<>();

        @Override
        public void send(String recipient, String resetUrl) {
            if (failAddresses.remove(recipient)) {
                failed.add(recipient);
                throw new IllegalStateException("fixture mail unavailable");
            }
            messages.add(new Message(recipient, resetUrl));
        }

        void failNextFor(String email) {
            failAddresses.add(email);
        }

        String receiveFailure() throws InterruptedException {
            return failed.poll(4, TimeUnit.SECONDS);
        }

        Message receive() throws InterruptedException {
            return messages.poll(4, TimeUnit.SECONDS);
        }
    }

    @BeforeEach
    void tables() {
        db.execute("""
                CREATE TABLE IF NOT EXISTS app_user (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    email VARCHAR(254) NOT NULL UNIQUE,
                    password_hash VARCHAR(255) NOT NULL,
                    status VARCHAR(16) NOT NULL
                )
                """);
        db.execute("""
                CREATE TABLE IF NOT EXISTS password_reset (
                    member_id BIGINT PRIMARY KEY REFERENCES app_user(id) ON DELETE CASCADE,
                    token_digest VARCHAR(64) NOT NULL UNIQUE,
                    password_version VARCHAR(64) NOT NULL,
                    issued_at_ms BIGINT NOT NULL,
                    expires_at_ms BIGINT NOT NULL
                )
                """);
    }

    @Test
    void resetsThroughMailLinkAndRevokesExistingSession() throws Exception {
        String email = register();
        var existing = login(email, "FixtureBefore9");
        String token = link(email);
        assertThat(db.queryForObject("""
                SELECT r.token_digest FROM password_reset r JOIN app_user u ON r.member_id = u.id
                WHERE u.email = ?
                """, String.class, email)).hasSize(64).isNotEqualTo(token);
        mvc.perform(completion(token, "weak")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PASSWORD"));
        mvc.perform(completion(token, "FixtureAfter9")).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/sessions/current").session(existing)).andExpect(status().isUnauthorized());
        login(email, "FixtureAfter9");
        mvc.perform(completion(token, "FixtureAgain9")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RESET_LINK"));
    }

    @Test
    void rejectsExpiredLinkWithoutChangingPassword() throws Exception {
        String email = register();
        String token = link(email);
        db.update("UPDATE password_reset SET expires_at_ms = 0 WHERE member_id = (SELECT id FROM app_user WHERE email = ?)",
                email);
        mvc.perform(completion(token, "FixtureAfter9")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RESET_LINK"));
        login(email, "FixtureBefore9");
    }

    @Test
    void acceptsUnknownAddressWithTheSameEmptyResponse() throws Exception {
        mvc.perform(jsonPost("/api/v1/password-resets", Map.of("email", "absent@example.invalid")))
                .andExpect(status().isAccepted()).andExpect(content().string(""));
    }

    @Test
    void failedFirstDeliveryDoesNotBlockImmediateNewRequest() throws Exception {
        String email = register();
        mail.failNextFor(email);
        requestLink(email);
        assertThat(mail.receiveFailure()).isEqualTo(email);
        awaitRelease(email);
        awaitCondition(() -> digestsFor(email).isEmpty());
        mvc.perform(completion(link(email), "FixtureAfter9")).andExpect(status().isNoContent());
    }

    @Test
    void failedReissueRestoresPreviouslyDeliveredUnexpiredLink() throws Exception {
        String email = register();
        String previousToken = link(email);
        String previousDigest = digestsFor(email).get(0);
        db.update("""
                UPDATE password_reset SET issued_at_ms = 0
                WHERE member_id = (SELECT id FROM app_user WHERE email = ?)
                """, email);
        mail.failNextFor(email);
        requestLink(email);
        assertThat(mail.receiveFailure()).isEqualTo(email);
        awaitRelease(email);
        awaitCondition(() -> digestsFor(email).equals(java.util.List.of(previousDigest)));
        mvc.perform(completion(previousToken, "FixtureAfter9")).andExpect(status().isNoContent());
    }

    private java.util.List<String> digestsFor(String email) {
        return db.queryForList("""
                SELECT r.token_digest FROM password_reset r JOIN app_user u ON r.member_id = u.id
                WHERE u.email = ?
                """, String.class, email);
    }

    // 테스트 우편함은 send가 반환하기 전에 메시지를 전달한다. 동일 주소의 다음 요청은
    // 워커가 DB 복구와 중복 방지 슬롯 해제를 마친 뒤에만 별도 요청으로 접수된다.
    private void awaitRelease(String email) throws InterruptedException {
        var pending = (Map<?, ?>) org.springframework.test.util.ReflectionTestUtils.getField(resets, "pending");
        assertThat(pending).isNotNull();
        awaitCondition(() -> {
            synchronized (resets) {
                return !pending.containsKey(email);
            }
        });
    }

    private static void awaitCondition(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private void requestLink(String email) throws Exception {
        mvc.perform(jsonPost("/api/v1/password-resets", Map.of("email", email))).andExpect(status().isAccepted());
    }

    private String register() throws Exception {
        String email = UUID.randomUUID() + "@example.invalid";
        mvc.perform(jsonPost("/api/v1/members", Map.of("email", email, "password", "FixtureBefore9")))
                .andExpect(status().isCreated());
        return email;
    }

    private MockHttpSession login(String email, String password) throws Exception {
        return (MockHttpSession) mvc.perform(
                jsonPost("/api/v1/sessions", Map.of("email", email, "password", password)))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private String link(String email) throws Exception {
        requestLink(email);
        var message = mail.receive();
        assertThat(message).isNotNull();
        assertThat(message.email()).isEqualTo(email);
        awaitRelease(email);
        URI url = URI.create(message.link());
        assertThat(url.getQuery()).isNull();
        assertThat(url.getFragment()).startsWith("reset=");
        return url.getFragment().substring("reset=".length());
    }

    private MockHttpServletRequestBuilder completion(String token, String password) throws Exception {
        return jsonPost("/api/v1/password-resets/complete", Map.of("token", token, "newPassword", password));
    }

    private MockHttpServletRequestBuilder jsonPost(String path, Object payload) throws Exception {
        return post(path).header("X-Jinsang-Request", "1").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload));
    }
}
