package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

abstract class AuthContract {
    private static final String DUMMY_PASSWORD = "synthetic-pass-123";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired protected JdbcTemplate jdbc;

    @Test
    void createsOneAccountWithNormalizedEmailAndStoredPasswordHash() throws Exception {
        String email = fixture();
        mvc.perform(credentials("/api/v1/members", email.toUpperCase(java.util.Locale.ROOT), DUMMY_PASSWORD))
                .andExpect(status().isCreated());
        mvc.perform(credentials("/api/v1/members", email, DUMMY_PASSWORD))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE_EMAIL"));
        assertThat(jdbc.queryForList("SELECT password_hash FROM app_user WHERE email = ?", String.class, email))
                .hasSize(1).allSatisfy(hash -> assertThat(hash).startsWith("pbkdf2-sha256$600000$")
                        .doesNotContain(DUMMY_PASSWORD));
    }

    @Test
    void rejectsInvalidRegistrationWithoutWritingRow() throws Exception {
        String email = fixture();
        mvc.perform(credentials("/api/v1/members", "not-an-email", DUMMY_PASSWORD))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_EMAIL"));
        mvc.perform(credentials("/api/v1/members", email, "short"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PASSWORD"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE email IN (?, ?)",
                Integer.class, email, "not-an-email")).isZero();
    }

    @Test
    void startsFreshSessionAndRestoresOnlyItsMemberUntilLogout() throws Exception {
        String email = registered();
        var previous = new MockHttpSession();
        var login = mvc.perform(credentials("/api/v1/sessions", email, DUMMY_PASSWORD).session(previous))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(email))
                .andReturn();
        MockHttpSession session = (MockHttpSession) login.getRequest().getSession(false);
        assertThat(session).isNotNull();
        assertThat(previous.isInvalid()).isTrue();
        assertThat(session.getId()).isNotEqualTo(previous.getId());
        mvc.perform(get("/api/v1/sessions/current").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(email));
        mvc.perform(delete("/api/v1/sessions/current").session(session).header("X-Jinsang-Request", "1"))
                .andExpect(status().isNoContent());
        assertThat(session.isInvalid()).isTrue();
        mvc.perform(get("/api/v1/sessions/current")).andExpect(status().isUnauthorized());
    }

    @Test
    void deniesWrongOrDeactivatedCredentialsAndExpiresExistingSession() throws Exception {
        String email = registered();
        mvc.perform(credentials("/api/v1/sessions", email, "synthetic-wrong-9"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        MockHttpSession session = (MockHttpSession) mvc.perform(credentials("/api/v1/sessions", email, DUMMY_PASSWORD))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
        jdbc.update("UPDATE app_user SET status = 'DELETING' WHERE email = ?", email);
        mvc.perform(credentials("/api/v1/sessions", email, DUMMY_PASSWORD)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/sessions/current").session(session)).andExpect(status().isUnauthorized());
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void passwordChangeRequiresSessionAndKeepsHashAndSessionOnValidationFailure() throws Exception {
        String email = registered();
        String hash = jdbc.queryForObject("SELECT password_hash FROM app_user WHERE email = ?", String.class, email);
        mvc.perform(passwordChange(DUMMY_PASSWORD, "updated-123")).andExpect(status().isUnauthorized());
        MockHttpSession session = loginSession(email, DUMMY_PASSWORD);
        mvc.perform(passwordChange("wrong-password-1", "updated-123").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("WRONG_CURRENT_PASSWORD"));
        mvc.perform(passwordChange(DUMMY_PASSWORD, "weak").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PASSWORD"));
        mvc.perform(passwordChange(DUMMY_PASSWORD, DUMMY_PASSWORD).session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("SAME_PASSWORD"));
        assertThat(jdbc.queryForObject("SELECT password_hash FROM app_user WHERE email = ?", String.class, email))
                .isEqualTo(hash);
        mvc.perform(get("/api/v1/sessions/current").session(session)).andExpect(status().isOk());
    }

    @Test
    void updatesHashAndInvalidatesBothSessionsAfterSuccessfulPasswordChange() throws Exception {
        String email = registered();
        MockHttpSession session = loginSession(email, DUMMY_PASSWORD);
        MockHttpSession otherSession = loginSession(email, DUMMY_PASSWORD);
        String freshPassword = "new-synthetic-pass-4";
        mvc.perform(passwordChange(DUMMY_PASSWORD, freshPassword).session(session)).andExpect(status().isNoContent());
        assertThat(session.isInvalid()).isTrue();
        mvc.perform(get("/api/v1/sessions/current").session(otherSession)).andExpect(status().isUnauthorized());
        mvc.perform(credentials("/api/v1/sessions", email, DUMMY_PASSWORD)).andExpect(status().isUnauthorized());
        assertThat(loginSession(email, freshPassword)).isNotNull();
    }

    private MockHttpSession loginSession(String email, String password) throws Exception {
        return (MockHttpSession) mvc.perform(credentials("/api/v1/sessions", email, password))
                .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private MockHttpServletRequestBuilder passwordChange(String current, String replacement) throws Exception {
        return patch("/api/v1/members/me/password").header("X-Jinsang-Request", "1")
                .header("Origin", "http://localhost").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("currentPassword", current, "newPassword", replacement)));
    }

    private String registered() throws Exception {
        String email = fixture();
        mvc.perform(credentials("/api/v1/members", email, DUMMY_PASSWORD)).andExpect(status().isCreated());
        return email;
    }

    private MockHttpServletRequestBuilder credentials(String path, String email, String password) throws Exception {
        return post(path).header("X-Jinsang-Request", "1").header("Origin", "http://localhost")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", email, "password", password)));
    }

    private String fixture() {
        return "it-" + UUID.randomUUID() + "@example.invalid";
    }
}
