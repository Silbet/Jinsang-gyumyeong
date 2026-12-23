package com.jinsang.dex;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
class BehaviorDexMySqlTest {
    private static final String HEADER = "X-Jinsang-Request";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired BehaviorDexCatalog catalog;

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
    void persistsQuizUnlocksAcrossCategoriesAndCascadesOnWithdrawal() throws Exception {
        var user = signupAndLogin();

        mvc.perform(get("/api/v1/behavior-dex").session(user.session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(32))
                .andExpect(jsonPath("$.unlockedCount").value(0));

        // Same-origin header required
        mvc.perform(post("/api/v1/behavior-dex/A01/quiz")
                        .session(user.session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"selectedIndex\":1}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REQUEST_ORIGIN_REJECTED"));

        // Malformed JSON returns 400
        mvc.perform(post("/api/v1/behavior-dex/A01/quiz")
                        .session(user.session)
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{bad"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DEX_REQUEST"));

        int a01Answer = catalog.findByCode("A01").orElseThrow().quiz().correctIndex();
        int b01Answer = catalog.findByCode("B01").orElseThrow().quiz().correctIndex();

        mvc.perform(post("/api/v1/behavior-dex/A01/quiz")
                        .session(user.session)
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("selectedIndex", a01Answer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correct").value(true))
                .andExpect(jsonPath("$.newlyUnlocked").value(true))
                .andExpect(jsonPath("$.dex.unlockedCount").value(1));

        mvc.perform(post("/api/v1/behavior-dex/B01/quiz")
                        .session(user.session)
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("selectedIndex", b01Answer))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.correct").value(true))
                .andExpect(jsonPath("$.dex.unlockedCount").value(2));

        Integer beforeWithdraw = jdbc.queryForObject(
                "SELECT COUNT(*) FROM behavior_dex_unlock WHERE member_id = ?", Integer.class, user.memberId);
        assertThat(beforeWithdraw).isEqualTo(2);

        mvc.perform(delete("/api/v1/members/me")
                        .session(user.session)
                        .header(HEADER, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "memberId", user.memberId,
                                "currentPassword", user.password,
                                "confirmation", "회원 탈퇴"))))
                .andExpect(status().isNoContent());

        Integer afterWithdraw = jdbc.queryForObject(
                "SELECT COUNT(*) FROM behavior_dex_unlock WHERE member_id = ?", Integer.class, user.memberId);
        assertThat(afterWithdraw).isZero();
    }

    private AuthUser signupAndLogin() throws Exception {
        String email = "dex-" + UUID.randomUUID() + "@example.invalid";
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
