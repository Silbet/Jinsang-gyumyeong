package com.jinsang.history;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mysql-it")
@EnabledIfEnvironmentVariable(named = "JG_MYSQL_IT_PORT", matches = "(?s).*")
class RecordDetailMySqlTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired RecordDetailService details;

    @DynamicPropertySource
    static void isolateDatabase(DynamicPropertyRegistry registry) {
        // Use the same dedicated loopback schema, non-root credentials and Flyway settings as history search.
        HistorySearchMySqlTest.isolateDatabase(registry);
    }

    @Test
    @Transactional
    void readsOnlyTheOwnersReviewedFinalRevisionOnMigratedMySql() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("jinsang_it");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM flyway_schema_history
                WHERE version IN ('1','2','3','4','5','6','7','8','9','10','11','12') AND success = 1
                """, Integer.class)).isEqualTo(12);

        long owner = insertMember();
        long other = insertMember();
        String key = UUID.randomUUID().toString();
        String fingerprint = "b".repeat(64);
        jdbc.update("""
                INSERT INTO analysis_session
                    (owner_id, upload_request_key, upload_fingerprint, status, current_version, recorded_at, saved_at)
                VALUES (?, ?, ?, 'COMPLETED', 2, '2026-12-20 02:03:04.123', '2026-12-20 02:04:05.456')
                """, owner, key, fingerprint);
        long record = jdbc.queryForObject(
                "SELECT id FROM analysis_session WHERE owner_id = ? AND upload_request_key = ?", Long.class, owner, key);
        long used = insertReviewedRevision(record, 1);
        long later = insertReviewedRevision(record, 2);
        insertTurn(used, 2, "[이름] 안내", "CONFIRMED");
        insertTurn(used, 1, "첫 발언", "CONFIRMED");
        insertTurn(used, 3, "미확정 발언", "UNREVIEWED");
        insertTurn(later, 1, "다른 버전 발언", "CONFIRMED");
        // final_session_id is derived by MySQL, not supplied by the fixture.
        jdbc.update("""
                INSERT INTO analysis_result
                    (session_id, revision_id, attempt_no, request_key, request_fingerprint, status, disposition,
                     employee_level, customer_level, verdict, summary, empathy_text, assessments_json, response_json)
                VALUES (?, ?, 1, ?, ?, 'SUCCEEDED', 'FINAL', 'NONE', 'CAUTION', 'CUSTOMER',
                        '가상 요약', '가상 공감', '[]', '[]')
                """, record, used, key, fingerprint);
        jdbc.update("""
                INSERT INTO audio_asset (session_id, storage_key, mime_type, size_bytes, status)
                VALUES (?, ?, 'audio/webm', 1, 'ACTIVE')
                """, record, "synthetic/" + key);

        assertThat(details.find(owner, record).orElseThrow().hasAudio()).isFalse();
        jdbc.update("""
                INSERT INTO recorded_audio_blob (audio_asset_id, source_bytes, stt_consent_at)
                SELECT id, X'01', CURRENT_TIMESTAMP(3) FROM audio_asset WHERE session_id=?
                """, record);

        assertThat(details.find(other, record)).isEmpty();
        var detail = details.find(owner, record).orElseThrow();
        assertThat(detail.recordId()).isEqualTo(record);
        assertThat(detail.status()).isEqualTo(RecordDetailService.Status.COMPLETED);
        assertThat(detail.recordedAt()).isEqualTo(Instant.parse("2026-12-20T02:03:04.123Z"));
        assertThat(detail.savedAt()).isEqualTo(Instant.parse("2026-12-20T02:04:05.456Z"));
        assertThat(detail.hasAudio()).isTrue();
        assertThat(detail.result().verdict()).isEqualTo("CUSTOMER");
        assertThat(detail.transcript().version()).isEqualTo(1);
        assertThat(detail.transcript().turns()).extracting(RecordDetailService.Turn::redactedText)
                .containsExactly("첫 발언", "[이름] 안내");

        jdbc.update("UPDATE audio_asset SET status = 'DELETING' WHERE session_id = ?", record);
        var withoutAudio = details.find(owner, record).orElseThrow();
        assertThat(withoutAudio.hasAudio()).isFalse();
        assertThat(withoutAudio.result()).isEqualTo(detail.result());
        assertThat(withoutAudio.transcript()).isEqualTo(detail.transcript());
    }

    private long insertMember() {
        String email = UUID.randomUUID() + "@example.invalid";
        jdbc.update("INSERT INTO app_user (email, password_hash, status) VALUES (?, 'fixture', 'ACTIVE')", email);
        return jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class, email);
    }

    private long insertReviewedRevision(long record, int version) {
        jdbc.update("""
                INSERT INTO transcript_revision (session_id, version_no, mask_state, confirmed_at)
                VALUES (?, ?, 'REVIEWED', '2026-12-20 02:04:05.456')
                """, record, version);
        return jdbc.queryForObject("SELECT id FROM transcript_revision WHERE session_id = ? AND version_no = ?",
                Long.class, record, version);
    }

    private void insertTurn(long revision, int seq, String text, String review) {
        jdbc.update("""
                INSERT INTO utterance (revision_id, seq_no, speaker, redacted_text, origin, review_status, mask_mode)
                VALUES (?, ?, 'A', ?, 'STT', ?, 'AUTO')
                """, revision, seq, text, review);
    }
}
