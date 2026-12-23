package com.jinsang.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.jinsang.history.HistorySearchService.AuthenticatedOwner;
import com.jinsang.history.HistorySearchService.Filters;
import com.jinsang.history.HistorySearchService.Item;
import com.jinsang.history.HistorySearchService.Status;
import com.jinsang.history.HistorySearchService.Verdict;
import com.jinsang.testing.IsolatedTestDatabase;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mysql-it")
// Any present value enables the suite; validate syntax and range before connecting.
@EnabledIfEnvironmentVariable(named = "JG_MYSQL_IT_PORT", matches = "(?s).*")
class HistorySearchMySqlTest {

    @DynamicPropertySource
    static void isolateDatabase(DynamicPropertyRegistry registry) {
        int port = validatePort(System.getenv("JG_MYSQL_IT_PORT"));
        String user = requiredTestVariable("JG_MYSQL_IT_USER");
        String password = requiredTestVariable("JG_MYSQL_IT_PASSWORD");
        if ("root".equalsIgnoreCase(user.trim())) {
            throw new IllegalStateException("Use an account dedicated to jinsang_it, not root");
        }
        String url = "jdbc:mysql://127.0.0.1:" + port + "/jinsang_it"
                + "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
                + "&connectTimeout=3000&socketTimeout=5000";
        String locations = "classpath:db/migration,classpath:db/mysql";
        IsolatedTestDatabase.pin(registry, url, user, password, "jinsang_it", locations, "validate");
    }

    private static int validatePort(String value) {
        String message = "JG_MYSQL_IT_PORT must be an integer from 1 to 65535";
        if (value == null || !value.matches("[1-9][0-9]{0,4}")) {
            throw new IllegalStateException(message);
        }
        int port = Integer.parseInt(value);
        if (port > 65535) {
            throw new IllegalStateException(message);
        }
        return port;
    }

    private static String requiredTestVariable(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing isolated test variable: " + name);
        }
        return value;
    }


    private static final LocalDateTime T = LocalDateTime.parse("2026-12-16T12:00:00.123");
    private static final Filters ALL = new Filters(null, null, null, null);
    private static final String HASH = "b".repeat(64);
    @Autowired private HistorySearchService history;
    @Autowired private AnalysisSessionRepository sessions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager tx;
    @Autowired private Flyway flyway;

    @Test
    void migratesOnlyInTheDedicatedMySqlSchema() {
        var config = flyway.getConfiguration();
        assertThat(config.getDefaultSchema()).isEqualTo("jinsang_it");
        assertThat(config.getSchemas()).containsExactly("jinsang_it");
        assertThat(config.isCreateSchemas()).isFalse();
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("jinsang_it");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM jinsang_it.flyway_schema_history WHERE version IN ('1', '2')",
                Integer.class)).isEqualTo(2);
    }

    @Test
    @Transactional
    void isolatesOwnersAndHidesDeletingAndUnreceivedRecords() {
        long a = member("ACTIVE");
        long b = member("ACTIVE");
        long inactive = member("DELETING");
        long mine = session(a, "FAILED", T);
        long theirs = session(b, "STORED", T);
        session(a, "DELETING", T);
        session(a, "RECEIVING", T);
        session(a, "STORED", null);
        session(inactive, "STORED", T);
        audio(mine, "ACTIVE");

        assertThat(history.search(owner(a), ALL, null, 20).items())
                .containsExactly(new Item(mine, T, Status.FAILED, null, false));
        jdbc.update("""
                INSERT INTO recorded_audio_blob (audio_asset_id, source_bytes, stt_consent_at)
                SELECT id, X'01', CURRENT_TIMESTAMP(3) FROM audio_asset WHERE session_id=?
                """, mine);

        assertThat(history.search(owner(a), ALL, null, 20).items())
                .containsExactly(new Item(mine, T, Status.FAILED, null, true));
        assertThat(history.search(owner(b), ALL, null, 20).items()).extracting(Item::id).containsExactly(theirs);
        assertThat(history.search(owner(inactive), ALL, null, 20).items()).isEmpty();
    }

    @Test
    @Transactional
    void combinesSavedDatesStatusAndFinalVerdictWithoutLeakingDeferredOrDeletedAudio() {
        long a = member("ACTIVE");
        long completed = session(a, "COMPLETED", T);
        finalResult(completed, "CUSTOMER");
        audio(completed, "DELETING");
        finalResult(session(a, "COMPLETED", T.minusNanos(1_000_000)), "CUSTOMER");
        finalResult(session(a, "COMPLETED", T.plusDays(1)), "CUSTOMER");
        finalResult(session(a, "COMPLETED", T), "NEITHER");
        long defer = session(a, "NEEDS_INFO", T);
        long limit = session(a, "LIMIT_REACHED", T);
        deferredResult(defer);
        deferredResult(limit);
        long failed = session(a, "FAILED", T);
        audio(failed, "STAGED");
        // 정합성 이상을 모의: 이전 FINAL 결과가 남아도 현재 실패 상태에 판정을 노출하지 않는다.
        finalResult(failed, "CUSTOMER");

        var filter = new Filters(Instant.parse("2026-12-16T12:00:00.123Z"),
                Instant.parse("2026-12-17T12:00:00.123Z"), Status.COMPLETED, Verdict.CUSTOMER);
        assertThat(history.search(owner(a), filter, null, 20).items())
                .containsExactly(new Item(completed, T, Status.COMPLETED, Verdict.CUSTOMER, false, "fixture"));
        assertThat(history.search(owner(a), new Filters(null, null, Status.NEEDS_INFO, null), null, 20).items())
                .containsExactly(new Item(limit, T, Status.NEEDS_INFO, null, false),
                        new Item(defer, T, Status.NEEDS_INFO, null, false));
        assertThat(history.search(owner(a), new Filters(null, null, Status.FAILED, null), null, 20).items())
                .containsExactly(new Item(failed, T, Status.FAILED, null, false));
    }

    @Test
    @Transactional
    void usesStableKeysetOrderingAndRejectsDifferentOwnerOrFilter() {
        long a = member("ACTIVE");
        long b = member("ACTIVE");
        long firstId = session(a, "STORED", T.plusSeconds(1));
        long thirdId = session(a, "STORED", T);
        long secondId = session(a, "STORED", T);
        long fourthId = session(a, "STORED", T.minusSeconds(1));
        var first = history.search(owner(a), ALL, null, 2);
        var second = history.search(owner(a), ALL, first.nextCursor(), 2);
        assertThat(first.items()).extracting(Item::id).containsExactly(firstId, secondId);
        assertThat(second.items()).extracting(Item::id).containsExactly(thirdId, fourthId);
        assertThat(second.nextCursor()).isNull();
        assertThatIllegalArgumentException().isThrownBy(() -> history.search(owner(b), ALL, first.nextCursor(), 2));
        assertThatIllegalArgumentException().isThrownBy(() ->
                history.search(owner(a), new Filters(null, null, Status.STORED, null), first.nextCursor(), 2));
    }

    @Test
    void seesJpaWriteInsideTransactionAndAfterCommit() {
        var template = new TransactionTemplate(tx);
        long[] ids = template.execute(status -> {
            long a = member("ACTIVE");
            long id = sessions.save(AnalysisSession.storedAfterReview(a, key(), HASH, T.minusHours(1), T)).getId();
            assertThat(history.search(owner(a), ALL, null, 20).items()).extracting(Item::id).containsExactly(id);
            return new long[]{a, id};
        });
        try {
            assertThat(history.search(owner(ids[0]), ALL, null, 20).items())
                    .containsExactly(new Item(ids[1], T, Status.STORED, null, false));
        } finally {
            template.executeWithoutResult(status -> {
                jdbc.update("DELETE FROM analysis_session WHERE id = ? AND owner_id = ?", ids[1], ids[0]);
                jdbc.update("DELETE FROM app_user WHERE id = ?", ids[0]);
            });
        }
    }

    @Test
    void rejectsInvalidOwnerPageLengthTimeRangeAndVerdictCombination() {
        assertThatIllegalArgumentException().isThrownBy(() -> owner(0));
        assertThatIllegalArgumentException().isThrownBy(() -> history.search(owner(1), ALL, null, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> history.search(owner(1), ALL, null, 101));
        assertThatIllegalArgumentException().isThrownBy(() -> new Filters(null, null, Status.FAILED, Verdict.BOTH));
        assertThatIllegalArgumentException().isThrownBy(() -> new Filters(Instant.EPOCH, Instant.EPOCH, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new Filters(Instant.EPOCH.plusNanos(1), null, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new Filters(Instant.MIN, null, null, null));
    }

    @Test
    void summarizesTitleToSingleLineAndPrefersAiSituationTitleOrConcreteContext() {
        assertThat(HistorySearchService.summarizeTitle(
                "{\"advice\":\"안내\",\"example\":\"예시\",\"situationTitle\":\"카페에서 영수증 없이 환불 요구하던 고객\"}",
                "[]",
                "양측 발언을 살펴보니 고객 측 주의 단계로 판단됐어요.",
                "카페 상황",
                Verdict.CUSTOMER))
                .isEqualTo("카페에서 영수증 없이 환불 요구하던 고객");
        assertThat(HistorySearchService.summarizeTitle(
                "[]",
                "[{\"role\":\"CUSTOMER\",\"level\":\"CAUTION\",\"reason\":\"영수증 없이 전액 환불을 반복 요구하는 행동이 확인됐어요.\"}]",
                "양측 발언을 살펴보니 고객 측 주의 단계로 판단됐어요.",
                null,
                Verdict.CUSTOMER))
                .isEqualTo("영수증 없이 전액 환불을 반복 요구");
        assertThat(HistorySearchService.summarizeTitle(
                "고객이 절반 이상 마신 음료의 전액 환불을 요구했어요. 직원은 기준을 차분히 안내했어요.",
                "카페 카운터 상황"))
                .isEqualTo("고객이 절반 이상 마신 음료의 전액 환불을 요구했어요");
        assertThat(HistorySearchService.summarizeTitle(null, "  카페 마감 시간  \n  재요구 상황이에요.  "))
                .isEqualTo("카페 마감 시간 재요구 상황");
        assertThat(HistorySearchService.summarizeTitle("   ", "   ")).isNull();
        String longTitle = HistorySearchService.summarizeTitle(
                "매장 영업 종료 후에도 자리를 비우지 않고 별점 1점을 남기겠다고 반복 압박하며 무료 추가 서비스를 요구한 갈등 상황이에요",
                null);
        assertThat(longTitle).endsWith("…").hasSizeLessThanOrEqualTo(44);
    }

    private long member(String state) {
        String email = key() + "@test.invalid";
        jdbc.update("INSERT INTO app_user (email, password_hash, status) VALUES (?, 'fixture', ?)", email, state);
        return jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class, email);
    }

    private long session(long ownerId, String state, LocalDateTime savedAt) {
        String key = key();
        jdbc.update("""
                INSERT INTO analysis_session (owner_id, upload_request_key, upload_fingerprint, status, recorded_at, saved_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, ownerId, key, HASH, state, T, savedAt);
        return jdbc.queryForObject("SELECT id FROM analysis_session WHERE owner_id = ? AND upload_request_key = ?",
                Long.class, ownerId, key);
    }

    private void audio(long id, String state) {
        jdbc.update("""
                INSERT INTO audio_asset (session_id, storage_key, mime_type, size_bytes, status)
                VALUES (?, ?, 'audio/webm', 1, ?)
                """, id, "synthetic/" + id, state);
    }

    private Long revision(long id) {
        jdbc.update("INSERT INTO transcript_revision (session_id, version_no) VALUES (?, 1)", id);
        return jdbc.queryForObject("SELECT id FROM transcript_revision WHERE session_id = ?", Long.class, id);
    }

    private void finalResult(long id, String verdict) {
        jdbc.update("""
                INSERT INTO analysis_result (session_id, revision_id, attempt_no, request_key, request_fingerprint,
                  status, disposition, employee_level, customer_level, verdict, summary, empathy_text, assessments_json, response_json)
                VALUES (?, ?, 1, 'synthetic', ?, 'SUCCEEDED', 'FINAL', 'NONE', ?, ?, 'fixture', 'fixture', '[]', '[]')
                """, id, revision(id), HASH, "CUSTOMER".equals(verdict) ? "CAUTION" : "NONE", verdict);
    }

    private void deferredResult(long id) {
        jdbc.update("""
                INSERT INTO analysis_result (session_id, revision_id, attempt_no, request_key, request_fingerprint,
                  status, disposition, missing_context_json)
                VALUES (?, ?, 1, 'synthetic', ?, 'SUCCEEDED', 'DEFERRED', '[]')
                """, id, revision(id), HASH);
    }

    private AuthenticatedOwner owner(long id) {
        return new AuthenticatedOwner(id);
    }

    private String key() {
        return UUID.randomUUID().toString();
    }
}
