package com.jinsang.daily;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.testing.IsolatedTestDatabase;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("mysql-it")
@EnabledIfEnvironmentVariable(named = "JG_MYSQL_IT_PORT", matches = "(?s).*")
class DailyCaseMySqlTest {
    private static final String HEADER = "X-Jinsang-Request";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        String port = System.getenv("JG_MYSQL_IT_PORT");
        String user = System.getenv("JG_MYSQL_IT_USER");
        String password = System.getenv("JG_MYSQL_IT_PASSWORD");
        if (port == null || !port.matches("[1-9][0-9]{0,4}") || Integer.parseInt(port) > 65535
                || user == null || user.isBlank() || "root".equalsIgnoreCase(user.trim())
                || password == null || password.isBlank()) {
            throw new IllegalStateException("Isolated DB required");
        }
        IsolatedTestDatabase.pin(registry, "jdbc:mysql://127.0.0.1:" + port
                + "/jinsang_it?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
                + "&connectTimeout=3000&socketTimeout=45000&rewriteBatchedStatements=true",
                user, password, "jinsang_it",
                "classpath:db/migration,classpath:db/mysql", "validate");
    }

    @Test
    void persistsVotesAcrossMembersCalculatesRatiosAndCascadesOnWithdrawal() throws Exception {
        var user1 = signupAndLogin();
        var user2 = signupAndLogin();

        // Spoiler-free before vote
        String initialBody = mvc.perform(get("/api/v1/daily-cases/today").session(user1.session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myStage1Verdict").isEmpty())
                .andExpect(jsonPath("$.stage1Reveal").isEmpty())
                .andExpect(jsonPath("$.extraContext").isEmpty())
                .andReturn().getResponse().getContentAsString();
        JsonNode initial = json.readTree(initialBody);
        String caseDate = initial.get("caseDate").asText();
        String caseCode = initial.get("caseCode").asText();

        // Missing same-origin header rejected
        mvc.perform(post("/api/v1/daily-cases/today/votes")
                        .session(user1.session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "caseDate", caseDate, "caseCode", caseCode, "stage", 1, "verdict", "EMPLOYEE"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REQUEST_ORIGIN_REJECTED"));

        // Malformed JSON returns 400 INVALID_CASE_REQUEST instead of 500
        mvc.perform(post("/api/v1/daily-cases/today/votes")
                        .session(user1.session)
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CASE_REQUEST"));

        // Stage 1 votes from two members
        mvc.perform(post("/api/v1/daily-cases/today/votes")
                        .session(user1.session)
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "caseDate", caseDate, "caseCode", caseCode, "stage", 1, "verdict", "EMPLOYEE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myStage1Verdict").value("EMPLOYEE"))
                .andExpect(jsonPath("$.stage1Reveal.judgment.verdict").isNotEmpty())
                .andExpect(jsonPath("$.extraContext.summary").isNotEmpty());

        mvc.perform(post("/api/v1/daily-cases/today/votes")
                        .session(user2.session)
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "caseDate", caseDate, "caseCode", caseCode, "stage", 1, "verdict", "CUSTOMER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myStage1Verdict").value("CUSTOMER"))
                .andExpect(jsonPath("$.stage1Reveal.tally.totalVotes").value(2));

        // Stage 2 vote from user1
        mvc.perform(post("/api/v1/daily-cases/today/votes")
                        .session(user1.session)
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "caseDate", caseDate, "caseCode", caseCode, "stage", 2, "verdict", "BOTH"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myStage2Verdict").value("BOTH"))
                .andExpect(jsonPath("$.stage2Reveal.judgment.changeNote").isNotEmpty())
                .andExpect(jsonPath("$.stage2Reveal.tally.totalVotes").value(1));

        Integer beforeWithdraw = jdbc.queryForObject(
                "SELECT COUNT(*) FROM daily_case_vote WHERE member_id = ?", Integer.class, user1.memberId);
        assertThat(beforeWithdraw).isEqualTo(2);

        // Account withdrawal cascades daily_case_vote via FK ON DELETE CASCADE
        mvc.perform(delete("/api/v1/members/me")
                        .session(user1.session)
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "memberId", user1.memberId,
                                "currentPassword", user1.password,
                                "confirmation", "회원 탈퇴"))))
                .andExpect(status().isNoContent());

        Integer afterWithdraw = jdbc.queryForObject(
                "SELECT COUNT(*) FROM daily_case_vote WHERE member_id = ?", Integer.class, user1.memberId);
        assertThat(afterWithdraw).isZero();
    }

    private AuthUser signupAndLogin() throws Exception {
        String email = "daily-" + UUID.randomUUID() + "@example.invalid";
        String password = "Test7-" + UUID.randomUUID().toString().substring(0, 12);
        mvc.perform(post("/api/v1/members")
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isCreated());
        var result = mvc.perform(post("/api/v1/sessions")
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        long memberId = json.readTree(result.getResponse().getContentAsString()).get("memberId").asLong();
        return new AuthUser(memberId, password, (MockHttpSession) result.getRequest().getSession(false));
    }

    private record AuthUser(long memberId, String password, MockHttpSession session) {}
}
