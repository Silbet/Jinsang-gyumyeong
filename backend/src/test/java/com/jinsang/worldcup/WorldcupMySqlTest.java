package com.jinsang.worldcup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.testing.IsolatedTestDatabase;
import java.util.ArrayList;
import java.util.List;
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
class WorldcupMySqlTest {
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
    void persistsWeeklyWorldcupBracketAndCascadesOnWithdrawal() throws Exception {
        var user = signupAndLogin();

        var currentRes = mvc.perform(get("/api/v1/worldcup/current").session(user.session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contenders.length()").value(16))
                .andExpect(jsonPath("$.myResult").doesNotExist())
                .andReturn();
        JsonNode root = json.readTree(currentRes.getResponse().getContentAsString());
        String seasonWeek = root.get("seasonWeek").asText();
        String seasonCode = root.get("seasonCode").asText();
        List<String> codes = new ArrayList<>();
        for (JsonNode c : root.get("contenders")) {
            codes.add(c.get("code").asText());
        }

        long beforeParticipants = root.path("stats").path("totalParticipants").asLong();
        var req = WorldcupTest.buildCompleteRequest(seasonWeek, seasonCode, codes, true);

        // Same-origin header required
        mvc.perform(post("/api/v1/worldcup/current/complete")
                        .session(user.session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(req)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REQUEST_ORIGIN_REJECTED"));

        // Complete tournament persists 1 entry + 15 match picks
        mvc.perform(post("/api/v1/worldcup/current/complete")
                        .session(user.session)
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myResult.winnerCode").value(codes.get(0)))
                .andExpect(jsonPath("$.stats.totalParticipants").value(beforeParticipants + 1));

        Long entryId = jdbc.queryForObject(
                "SELECT id FROM worldcup_entry WHERE member_id = ?", Long.class, user.memberId);
        assertThat(entryId).isNotNull();
        Integer picksBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM worldcup_match_pick WHERE entry_id = ?", Integer.class, entryId);
        assertThat(picksBefore).isEqualTo(15);

        // Withdrawal cascades cleanly across both tables
        mvc.perform(delete("/api/v1/members/me")
                        .session(user.session)
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "memberId", user.memberId,
                                "currentPassword", user.password,
                                "confirmation", "회원 탈퇴"))))
                .andExpect(status().isNoContent());

        Integer entriesAfter = jdbc.queryForObject(
                "SELECT COUNT(*) FROM worldcup_entry WHERE member_id = ?", Integer.class, user.memberId);
        Integer picksAfter = jdbc.queryForObject(
                "SELECT COUNT(*) FROM worldcup_match_pick WHERE entry_id = ?", Integer.class, entryId);
        assertThat(entriesAfter).isZero();
        assertThat(picksAfter).isZero();
    }

    private AuthUser signupAndLogin() throws Exception {
        String email = "wc-" + UUID.randomUUID() + "@example.invalid";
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
