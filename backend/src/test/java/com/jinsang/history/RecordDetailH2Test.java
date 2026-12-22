package com.jinsang.history;

import static org.hamcrest.Matchers.nullValue;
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
class RecordDetailH2Test {
    private static final String BASE = "/api/v1/records/";
    private static final String FIXTURE_SECRET = "record-fixture-only-84!";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    private MockHttpSession owner;
    private MockHttpSession other;
    private long ownerId;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        IsolatedTestDatabase.pin(registry, "jdbc:h2:mem:jinsang_record_detail;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", "public", "classpath:db/migration", "none");
    }

    @BeforeEach
    void newFixture() throws Exception {
        // Minimal projections of V2 for H2; this is not a test of actually applying the MySQL migration.
        jdbc.execute("CREATE TABLE IF NOT EXISTS app_user (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "email VARCHAR(254) UNIQUE, password_hash VARCHAR(255) NOT NULL, status VARCHAR(16) NOT NULL)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS analysis_session (id BIGINT PRIMARY KEY, owner_id BIGINT, "
                + "status VARCHAR(24), current_version INT, recorded_at DATETIME(3), saved_at DATETIME(3), "
                + "job_token CHAR(36), job_deadline DATETIME(3))");
        jdbc.execute("CREATE TABLE IF NOT EXISTS audio_asset (id BIGINT UNIQUE, session_id BIGINT PRIMARY KEY, status VARCHAR(16), "
                + "storage_key VARCHAR(255))");
        jdbc.execute("CREATE TABLE IF NOT EXISTS recorded_audio_blob (audio_asset_id BIGINT PRIMARY KEY, "
                + "stt_consent_at DATETIME(3))");
        jdbc.execute("CREATE TABLE IF NOT EXISTS transcript_revision (id BIGINT PRIMARY KEY, session_id BIGINT, "
                + "version_no INT, user_speaker VARCHAR(8), employee_speaker VARCHAR(8), context_redacted TEXT, "
                + "mask_state VARCHAR(16), confirmed_at DATETIME(3))");
        jdbc.execute("CREATE TABLE IF NOT EXISTS utterance (id BIGINT PRIMARY KEY, revision_id BIGINT, "
                + "seq_no INT, speaker VARCHAR(8), redacted_text TEXT, origin VARCHAR(16), mask_mode VARCHAR(16), "
                + "start_ms INT, end_ms INT, review_status VARCHAR(16))");
        jdbc.execute("CREATE TABLE IF NOT EXISTS analysis_result (id BIGINT PRIMARY KEY, revision_id BIGINT, "
                + "final_session_id BIGINT UNIQUE, status VARCHAR(16), disposition VARCHAR(16), verdict VARCHAR(8), "
                + "employee_level VARCHAR(8), customer_level VARCHAR(8), summary VARCHAR(500), empathy_text TEXT, "
                + "session_id BIGINT, prompt_version VARCHAR(32), assessments_json TEXT, response_json TEXT, "
                + "missing_context_json TEXT)");
        for (String table : new String[] {"analysis_result", "utterance", "transcript_revision", "recorded_audio_blob", "audio_asset",
                "analysis_session", "app_user"}) {
            jdbc.update("DELETE FROM " + table);
        }
        owner = login("detail-owner@example.invalid");
        other = login("detail-other@example.invalid");
        ownerId = jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class,
                "detail-owner@example.invalid");
        jdbc.update("""
                INSERT INTO analysis_session (id,owner_id,status,current_version,recorded_at,saved_at) VALUES
                  (100, ?, 'COMPLETED', 2, '2026-12-20 02:03:04.123', '2026-12-20 02:04:05'),
                  (101, ?, 'STORED', 1, '2026-12-20 02:03:04', '2026-12-20 02:04:05'),
                  (102, ?, 'FAILED', 0, '2026-12-20 02:03:04', '2026-12-20 02:04:05'),
                  (103, ?, 'RECEIVING', 0, '2026-12-20 02:03:04', NULL),
                  (104, ?, 'DELETING', 0, '2026-12-20 02:03:04', '2026-12-20 02:04:05'),
                  (105, ?, 'LIMIT_REACHED', 0, '2026-12-20 02:03:04', '2026-12-20 02:04:05'),
                  (106, ?, 'COMPLETED', 0, '2026-12-20 02:03:04', '2026-12-20 02:04:05')
                """, ownerId, ownerId, ownerId, ownerId, ownerId, ownerId, ownerId);
        jdbc.update("INSERT INTO audio_asset VALUES (1, 100, 'ACTIVE', 'private/internal-key')");
        jdbc.update("INSERT INTO recorded_audio_blob VALUES (1, CURRENT_TIMESTAMP)");
        jdbc.update("""
                INSERT INTO transcript_revision VALUES
                   (11, 100, 1, 'A', 'A', '대본의 가림 상황', 'REVIEWED', '2026-12-20 02:04:05'),
                   (12, 100, 2, 'A', 'A', '같은 기록의 새 대본', 'REVIEWED', '2026-12-20 02:04:05'),
                   (21, 101, 1, 'A', 'A', '미검토 데이터', 'AUTO', NULL)
                """);
        jdbc.update("""
                INSERT INTO utterance VALUES
                  (80, 11, 2, 'B', '[이름] 안내 두 번째', 'STT', 'AUTO', 1000, 1500, 'CONFIRMED'),
                  (81, 11, 1, 'A', '첫 번째 발언', 'STT', 'NONE', 0, 1000, 'CONFIRMED'),
                  (82, 11, 3, 'A', '미확정 발언', 'STT', 'NONE', NULL, NULL, 'UNREVIEWED'),
                  (83, 12, 1, 'A', '새 버전 발언', 'MANUAL', 'NONE', NULL, NULL, 'CONFIRMED'),
                  (84, 21, 1, 'A', '미검토 발언', 'STT', 'NONE', 0, 100, 'CONFIRMED')
                """);
        jdbc.update("""
                INSERT INTO analysis_result VALUES
                    (120, 11, 100, 'SUCCEEDED', 'FINAL', 'NEITHER', 'NONE', 'MILD', '가상 판정', '가상 공감', 100, NULL, NULL, NULL, NULL)
                """);
    }

    @Test
    void completedResultUsesItsOwnReviewedRevisionAndOrdersConfirmedTurns() throws Exception {
        mvc.perform(get(BASE + 100).session(owner))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.recordId").value(100))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.recordedAt").value("2026-12-20T02:03:04.123Z"))
                .andExpect(jsonPath("$.hasAudio").value(true))
                .andExpect(jsonPath("$.transcript.version").value(1))
                .andExpect(jsonPath("$.transcript.turns.length()").value(2))
                .andExpect(jsonPath("$.transcript.turns[0].turnId").value(81))
                .andExpect(jsonPath("$.transcript.turns[1].redactedText").value("[이름] 안내 두 번째"))
                .andExpect(jsonPath("$.result.summary").value("가상 판정"))
                .andExpect(jsonPath("$.result.verdict").value("NEITHER"))
                .andExpect(jsonPath("$.storageKey").doesNotExist())
                .andExpect(jsonPath("$.sourceBytes").doesNotExist())
                .andExpect(jsonPath("$.ownerId").doesNotExist());
    }

    @Test
    void missingAudioDoesNotHideCompletedResultOrTranscript() throws Exception {
        jdbc.update("DELETE FROM audio_asset WHERE session_id = 100");
        mvc.perform(get(BASE + 100).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.hasAudio").value(false))
                .andExpect(jsonPath("$.transcript.version").value(1))
                .andExpect(jsonPath("$.result.verdict").value("NEITHER"));
    }

    @Test
    void takesIdentityOnlyFromAuthenticatedSessionAndHidesOtherOwners() throws Exception {
        mvc.perform(get(BASE + 100)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mvc.perform(get(BASE + 100).session(other)
                        .param("ownerId", Long.toString(ownerId)).header("X-Member-Id", Long.toString(ownerId)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RECORD_NOT_FOUND"));
        mvc.perform(get(BASE + 999).session(owner))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RECORD_NOT_FOUND"));
    }

    @Test
    void rejectingStaleOrInactiveAccountMatchesExistingAuth() throws Exception {
        jdbc.update("UPDATE app_user SET password_hash = 'synthetic-changed-value' WHERE email = ?",
                "detail-owner@example.invalid");
        mvc.perform(get(BASE + 100).session(owner)).andExpect(status().isUnauthorized());
        jdbc.update("UPDATE app_user SET status = 'DELETING' WHERE email = ?", "detail-other@example.invalid");
        mvc.perform(get(BASE + 100).session(other)).andExpect(status().isUnauthorized());
    }

    @Test
    void distinguishesStoredOrFailedOrDeferredFromResultsAndHidesUnreviewedTranscript() throws Exception {
        mvc.perform(get(BASE + 101).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("STORED"))
                .andExpect(jsonPath("$.transcript").value(nullValue()))
                .andExpect(jsonPath("$.result").value(nullValue()));
        mvc.perform(get(BASE + 102).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.result").value(nullValue()));
        mvc.perform(get(BASE + 105).session(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NEEDS_INFO"))
                .andExpect(jsonPath("$.result").value(nullValue()));
    }

    @Test
    void hidesIncompleteOrDeletingRecordsAndNeverFabricatesACompletedResult() throws Exception {
        mvc.perform(get(BASE + 103).session(owner)).andExpect(status().isNotFound());
        mvc.perform(get(BASE + 104).session(owner)).andExpect(status().isNotFound());
        mvc.perform(get(BASE + 106).session(owner)).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("RECORD_RESULT_UNAVAILABLE"));
        mvc.perform(get(BASE + "bad-id").session(owner)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RECORD_ID"));
    }

    @Test
    void expiredOwnedJobShowsRetryWithoutWritingOnGet() throws Exception {
        jdbc.update("""
                UPDATE analysis_session SET status='PROCESSING', job_token='expired-generation',
                    job_deadline=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE id=101
                """);
        jdbc.update("""
                UPDATE analysis_session SET status='TRANSCRIBING', job_token='active-generation',
                    job_deadline=TIMESTAMPADD(SECOND,30,CURRENT_TIMESTAMP(3)) WHERE id=102
                """);
        mvc.perform(get(BASE + 101).session(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));
        mvc.perform(get(BASE + 102).session(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("TRANSCRIBING"));
        mvc.perform(get(BASE + 101).session(other)).andExpect(status().isNotFound());
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
                "SELECT status FROM analysis_session WHERE id=101", String.class)).isEqualTo("PROCESSING");
    }
    @Test
    void returnsNewSttStatesWithoutExposingUnreviewedTranscript() throws Exception {
        for (String state : new String[] {"TRANSCRIBING", "PENDING_REVIEW"}) {
            jdbc.update("UPDATE analysis_session SET status = ? WHERE id = 101", state);
            mvc.perform(get(BASE + 101).session(owner))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value(state))
                    .andExpect(jsonPath("$.transcript").value(nullValue()))
                    .andExpect(jsonPath("$.result").value(nullValue()))
                    .andExpect(jsonPath("$.supplementRemaining").value(0));
        }
    }

    @Test
    void reportsRemainingSupplementsForDeferredRecordsAndZeroForCompletedOrLimitReached() throws Exception {
        jdbc.update("UPDATE analysis_session SET status = 'NEEDS_INFO', current_version = 1 WHERE id = 105");
        jdbc.update("""
                INSERT INTO transcript_revision VALUES
                   (31, 105, 1, 'A', 'A', '보완 전 상황', 'REVIEWED', '2026-12-20 02:04:05')
                """);
        jdbc.update("""
                INSERT INTO utterance VALUES
                  (91, 31, 1, 'A', '첫 발언', 'STT', 'NONE', 0, 500, 'CONFIRMED'),
                  (92, 31, 2, 'B', '둘째 발언', 'STT', 'NONE', 600, 1000, 'CONFIRMED')
                """);
        jdbc.update("""
                INSERT INTO analysis_result VALUES
                  (130, 31, NULL, 'SUCCEEDED', 'DEFERRED', NULL, NULL, NULL, NULL, NULL,
                   105, 'review-v1', NULL, NULL, '{"reason":"앞부분 누락","questions":["먼저 안내했나요?"]}')
                """);
        mvc.perform(get(BASE + 105).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NEEDS_INFO"))
                .andExpect(jsonPath("$.supplementRemaining").value(2))
                .andExpect(jsonPath("$.missing.reason").value("앞부분 누락"))
                .andExpect(jsonPath("$.missing.questions[0]").value("먼저 안내했나요?"));

        jdbc.update("UPDATE analysis_session SET status = 'LIMIT_REACHED' WHERE id = 105");
        mvc.perform(get(BASE + 105).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NEEDS_INFO"))
                .andExpect(jsonPath("$.supplementRemaining").value(0));

        mvc.perform(get(BASE + 100).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supplementRemaining").value(0));
    }

    @Test
    void readsLegacyReviewVersionsAndNewToolVersionResultsCompatibly() throws Exception {
        String legacyFindings = """
                [{"role":"EMPLOYEE","level":"NONE","type":null,"evidenceIds":[81],"reason":"절차 안내","impact":null,"alternative":null},
                 {"role":"CUSTOMER","level":"MILD","type":"폭언·모욕","evidenceIds":[80],"reason":"퉁명스러운 표현","impact":"불편 가능","alternative":"천천히 확인해 주세요."}]
                """;
        String responseJson = "{\"advice\":\"차분히 안내하세요.\",\"example\":\"확인 후 안내드릴게요.\"}";
        for (String legacyVersion : new String[] {"review-v1", "review-v2"}) {
            jdbc.update("""
                    UPDATE analysis_result SET prompt_version = ?, assessments_json = ?, response_json = ? WHERE id = 120
                    """, legacyVersion, legacyFindings, responseJson);
            mvc.perform(get(BASE + 100).session(owner))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.findings.length()").value(2))
                    .andExpect(jsonPath("$.result.findings[1].type").value("폭언·모욕"))
                    .andExpect(jsonPath("$.result.findings[1].ruleId").value(nullValue()))
                    .andExpect(jsonPath("$.result.response.advice").value("차분히 안내하세요."));
        }

        String toolFindings = """
                [{"role":"EMPLOYEE","level":"NONE","type":null,"evidenceIds":[81],"reason":"절차 안내","impact":null,"alternative":null,"ruleId":"G1"},
                 {"role":"CUSTOMER","level":"MILD","type":null,"evidenceIds":[80],"reason":"퉁명스러운 재촉","impact":"불편 가능","alternative":"천천히 확인해 주세요.","ruleId":"G2"}]
                """;
        jdbc.update("""
                UPDATE analysis_result SET prompt_version = 'tool-v1', assessments_json = ?, response_json = ? WHERE id = 120
                """, toolFindings, responseJson);
        mvc.perform(get(BASE + 100).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.findings.length()").value(2))
                .andExpect(jsonPath("$.result.findings[0].ruleId").value("G1"))
                .andExpect(jsonPath("$.result.findings[1].ruleId").value("G2"))
                .andExpect(jsonPath("$.result.findings[1].type").value(nullValue()))
                .andExpect(jsonPath("$.result.response.example").value("확인 후 안내드릴게요."));
    }
    private MockHttpSession login(String email) throws Exception {
        String credentials = "{\"email\":\"" + email + "\",\"password\":\"" + FIXTURE_SECRET + "\"}";
        mvc.perform(post("/api/v1/members").header("X-Jinsang-Request", "1")
                .contentType(MediaType.APPLICATION_JSON).content(credentials)).andExpect(status().isCreated());
        return (MockHttpSession) mvc.perform(post("/api/v1/sessions").header("X-Jinsang-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON).content(credentials)).andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }
}
