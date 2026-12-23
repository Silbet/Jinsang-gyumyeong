package com.jinsang.recording;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jinsang.testing.IsolatedTestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
@ActiveProfiles("test")
class HistoryFilterH2Test {
    private static final String BASE = "/api/v1/records";
    private static final String SECRET = "history-filter-fixture-99!";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    private MockHttpSession owner;
    private MockHttpSession other;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        IsolatedTestDatabase.pin(registry, "jdbc:h2:mem:jinsang_history_filter;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", "public", "classpath:db/migration", "none");
    }

    @BeforeEach
    void setUp() throws Exception {
        jdbc.execute("CREATE TABLE IF NOT EXISTS app_user (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "email VARCHAR(254) UNIQUE, password_hash VARCHAR(255) NOT NULL, status VARCHAR(16) NOT NULL)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS analysis_session (id BIGINT PRIMARY KEY, owner_id BIGINT, "
                + "status VARCHAR(24), current_version INT, recorded_at DATETIME(3), saved_at DATETIME(3), "
                + "job_token CHAR(36), job_deadline DATETIME(3))");
        jdbc.execute("CREATE TABLE IF NOT EXISTS audio_asset (id BIGINT UNIQUE, session_id BIGINT PRIMARY KEY, "
                + "status VARCHAR(16), storage_key VARCHAR(255))");
        jdbc.execute("CREATE TABLE IF NOT EXISTS recorded_audio_blob (audio_asset_id BIGINT PRIMARY KEY, "
                + "stt_consent_at DATETIME(3))");
        jdbc.execute("CREATE TABLE IF NOT EXISTS analysis_result (id BIGINT PRIMARY KEY, final_session_id BIGINT UNIQUE, "
                + "verdict VARCHAR(8), summary VARCHAR(500), response_json TEXT, assessments_json TEXT)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS transcript_revision (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "session_id BIGINT, version_no INT, mask_state VARCHAR(16), confirmed_at DATETIME(3), "
                + "context_redacted TEXT)");
        for (String table : new String[] {
                "analysis_result", "transcript_revision", "recorded_audio_blob", "audio_asset", "analysis_session", "app_user"
        }) {
            jdbc.update("DELETE FROM " + table);
        }

        owner = login("filter-owner@example.invalid");
        other = login("filter-other@example.invalid");
        long ownerId = jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class,
                "filter-owner@example.invalid");
        long otherId = jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class,
                "filter-other@example.invalid");

        jdbc.update("""
                INSERT INTO analysis_session (id, owner_id, status, current_version, recorded_at, saved_at) VALUES
                  (10, ?, 'COMPLETED', 1, '2026-12-10 01:00:00', '2026-12-10 01:05:00'),
                  (11, ?, 'COMPLETED', 1, '2026-12-15 01:00:00', '2026-12-15 01:05:00'),
                  (12, ?, 'NEEDS_INFO', 1, '2026-12-16 01:00:00', '2026-12-16 01:05:00'),
                  (13, ?, 'LIMIT_REACHED', 3, '2026-12-17 01:00:00', '2026-12-17 01:05:00'),
                  (14, ?, 'FAILED', 0, '2026-12-18 01:00:00', '2026-12-18 01:05:00'),
                  (15, ?, 'COMPLETED', 1, '2026-12-19 01:00:00', '2026-12-19 01:05:00'),
                  (20, ?, 'COMPLETED', 1, '2026-12-15 01:00:00', '2026-12-15 01:05:00')
                """, ownerId, ownerId, ownerId, ownerId, ownerId, ownerId, otherId);
        jdbc.update("""
                INSERT INTO analysis_result (id, final_session_id, verdict, summary, response_json, assessments_json) VALUES
                  (100, 10, 'NEITHER', '양측 모두 차분하게 환불 규정을 확인했어요. 특이 사항은 없었어요.', NULL, '[]'),
                  (101, 11, 'CUSTOMER', '양측 발언을 살펴보니 고객 측 주의 단계로 판단됐어요.',
                   '{"advice":"기준을 안내하세요.","example":"영수증 확인이 필요해요.","situationTitle":"카페에서 영수증 없이 환불 요구하던 고객"}',
                   '[{"role":"CUSTOMER","level":"CAUTION","reason":"영수증 없이 전액 환불을 반복 요구했어요."}]'),
                  (102, 15, 'CUSTOMER', '양측 발언을 살펴보니 고객 측 주의 단계로 판단됐어요.',
                   '{"advice":"기준을 유지하세요.","example":"영업 마감 시간입니다."}',
                   '[{"role":"CUSTOMER","level":"CAUTION","reason":"마감 시간 이후 별점 1점을 예고하며 매장 체류를 고집한 상황이에요."}]'),
                  (103, 20, 'CUSTOMER', '다른 사용자 기록 요약', NULL, '[]')
                """);
        jdbc.update("""
                INSERT INTO transcript_revision (session_id, version_no, mask_state, confirmed_at, context_redacted) VALUES
                  (12, 1, 'REVIEWED', '2026-12-16 01:02:00', '편의점 신분증 확인 요청 중 언쟁 상황'),
                  (13, 3, 'DRAFT', NULL, '미검토 원문은 노출되면 안 됨')
                """);
    }

    @Test
    void filtersOwnedRecordsByDateStatusVerdictAndCursor() throws Exception {
        mvc.perform(get(BASE).param("status", "NEEDS_INFO").session(owner))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(13))
                .andExpect(jsonPath("$.items[0].status").value("NEEDS_INFO"))
                .andExpect(jsonPath("$.items[0].title").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.items[1].id").value(12))
                .andExpect(jsonPath("$.items[1].title").value("편의점 신분증 확인 요청 중 언쟁 상황"));

        mvc.perform(get(BASE).param("verdict", "CUSTOMER").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(15))
                .andExpect(jsonPath("$.items[0].title").value("마감 시간 이후 별점 1점을 예고하며 매장 체류를 고집한 상황"))
                .andExpect(jsonPath("$.items[1].id").value(11))
                .andExpect(jsonPath("$.items[1].title").value("카페에서 영수증 없이 환불 요구하던 고객"));

        mvc.perform(get(BASE)
                        .param("from", "2026-12-15T00:00:00.000Z")
                        .param("until", "2026-12-19T00:00:00.000Z")
                        .param("status", "COMPLETED")
                        .param("verdict", "CUSTOMER")
                        .session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(11));

        mvc.perform(get(BASE)
                        .param("verdict", "CUSTOMER")
                        .param("before", "15")
                        .session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(11));

        mvc.perform(get(BASE).param("verdict", "CUSTOMER").session(other))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(20));
    }

    @Test
    void checksAuthenticationFirstAndRejectsInvalidFilters() throws Exception {
        mvc.perform(get(BASE).param("status", "BAD"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));

        mvc.perform(get(BASE).param("status", "BAD").session(owner))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("INVALID_FILTER"));

        mvc.perform(get(BASE).param("verdict", "UNKNOWN").session(owner))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FILTER"));

        mvc.perform(get(BASE).param("status", "FAILED").param("verdict", "CUSTOMER").session(owner))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FILTER"));

        mvc.perform(get(BASE)
                        .param("from", "2026-12-19T00:00:00.000Z")
                        .param("until", "2026-12-19T00:00:00.000Z")
                        .session(owner))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FILTER"));

        mvc.perform(get(BASE).param("from", "2026-12-19T00:00:00+09:00").session(owner))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FILTER"));

        mvc.perform(get(BASE).param("from", "2026-12-19T00:00:00.000001Z").session(owner))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FILTER"));

        mvc.perform(get(BASE).param("status", "COMPLETED").param("status", "FAILED").session(owner))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FILTER"));

        mvc.perform(get(BASE).param("status", "").session(owner))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FILTER"));

        mvc.perform(get(BASE).param("before", "20").session(owner))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
    }

    private MockHttpSession login(String email) throws Exception {
        String body = "{\"email\":\"" + email + "\",\"password\":\"" + SECRET + "\"}";
        mvc.perform(post("/api/v1/members").header("X-Jinsang-Request", "1")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
        return (MockHttpSession) mvc.perform(post("/api/v1/sessions").header("X-Jinsang-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }
}
