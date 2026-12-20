package com.jinsang.transcript;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jinsang.history.HistorySearchService;
import com.jinsang.history.HistorySearchService.AuthenticatedOwner;
import com.jinsang.history.HistorySearchService.Filters;
import com.jinsang.history.HistorySearchService.Status;
import com.jinsang.testing.IsolatedTestDatabase;
import com.jinsang.transcript.ReviewTranscriptRequest.TurnInput;
import com.jinsang.transcript.TranscriptService.TranscribeOutcome;
import com.jinsang.transcript.audio.AudioStorage;
import com.jinsang.transcript.audio.StoredAudio;
import com.jinsang.transcript.stt.SttClient;
import com.jinsang.transcript.stt.SttTranscription;
import com.jinsang.transcript.stt.SttUtterance;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mysql-it")
@EnabledIfEnvironmentVariable(named = "JG_MYSQL_IT_PORT", matches = "(?s).*")
class TranscriptMySqlTest {
    private static final LocalDateTime NOW = LocalDateTime.parse("2026-12-21T03:00:00.123");

    @Autowired
    private TranscriptService transcriptService;

    @Autowired
    private HistorySearchService historySearchService;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private AudioStorage audioStorage;

    @MockitoBean
    private SttClient sttClient;

    @DynamicPropertySource
    static void isolateDatabase(DynamicPropertyRegistry registry) {
        int port = validatePort(System.getenv("JG_MYSQL_IT_PORT"));
        String user = required("JG_MYSQL_IT_USER");
        String password = required("JG_MYSQL_IT_PASSWORD");
        String url = "jdbc:mysql://127.0.0.1:" + port + "/jinsang_it"
                + "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
                + "&connectTimeout=3000&socketTimeout=5000";
        IsolatedTestDatabase.pin(registry, url, user, password, "jinsang_it",
                "classpath:db/migration,classpath:db/mysql", "validate");
    }

    @Test
    void persistsSttAndReviewedTranscriptUnderRealMySqlV6Constraints() {
        long ownerId = insertMember();
        long sessionId = insertSession(ownerId);
        try {
            when(audioStorage.loadOriginalAudio(sessionId))
                    .thenReturn(Optional.of(new StoredAudio(new byte[] {1, 2, 3}, "audio/webm")));
            when(sttClient.transcribe(any(byte[].class), any()))
                    .thenReturn(new SttTranscription("mysql-ext-1", List.of(
                            new SttUtterance(Speaker.A, "가상 MySQL 발화 1", 0, 1000, new BigDecimal("0.9321")),
                            new SttUtterance(Speaker.B, "가상 MySQL 발화 2", 1100, 2200, new BigDecimal("0.8765")))));
            doNothing().when(sttClient).deleteExternalTranscript("mysql-ext-1");

            TranscribeOutcome created = transcriptService.transcribeAndStore(ownerId, sessionId);
            assertThat(created.created()).isTrue();
            assertThat(created.transcript().sessionStatus()).isEqualTo("PENDING_REVIEW");
            assertThat(created.transcript().versionNo()).isEqualTo(1);

            TranscribeOutcome retried = transcriptService.transcribeAndStore(ownerId, sessionId);
            assertThat(retried.created()).isFalse();
            verify(sttClient, times(1)).transcribe(any(byte[].class), any());
            verify(sttClient, times(1)).deleteExternalTranscript("mysql-ext-1");

            var history = historySearchService.search(
                    new AuthenticatedOwner(ownerId),
                    new Filters(null, null, Status.PENDING_REVIEW, null),
                    null,
                    10);
            assertThat(history.items()).extracting(HistorySearchService.Item::id).containsExactly(sessionId);

            TranscriptResponse reviewed = transcriptService.confirmReview(
                    ownerId,
                    sessionId,
                    new ReviewTranscriptRequest(
                            Speaker.B,
                            Speaker.B,
                            "가상 MySQL 상황 설명",
                            List.of(
                                    new TurnInput(Speaker.A, "수동 가림된 [정보] 발화", UtteranceOrigin.CORRECTED,
                                            MaskMode.MANUAL, 0, 1000, new BigDecimal("0.9321")),
                                    new TurnInput(Speaker.B, "직접 추가한 보완 문장", UtteranceOrigin.MANUAL,
                                            MaskMode.NONE, null, null, null))));

            assertThat(reviewed.maskState()).isEqualTo(MaskState.REVIEWED);
            assertThat(reviewed.employeeSpeaker()).isEqualTo(Speaker.B);
            assertThat(reviewed.customerSpeaker()).isEqualTo(Speaker.A);
            assertThat(reviewed.utterances()).hasSize(2);
        } finally {
            jdbc.update("DELETE u FROM utterance u JOIN transcript_revision r ON u.revision_id = r.id WHERE r.session_id = ?",
                    sessionId);
            jdbc.update("DELETE FROM transcript_revision WHERE session_id = ?", sessionId);
            jdbc.update("DELETE FROM analysis_session WHERE id = ?", sessionId);
            jdbc.update("DELETE FROM app_user WHERE id = ?", ownerId);
        }
    }

    private long insertMember() {
        String email = "mysql-tx-" + UUID.randomUUID() + "@test.invalid";
        jdbc.update("INSERT INTO app_user (email, password_hash, status) VALUES (?, 'fixture', 'ACTIVE')", email);
        return jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class, email);
    }

    private long insertSession(long ownerId) {
        String key = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO analysis_session
                    (owner_id, upload_request_key, upload_fingerprint, status, recorded_at, saved_at)
                VALUES (?, ?, ?, 'STORED', ?, ?)
                """, ownerId, key, "c".repeat(64), NOW, NOW);
        return jdbc.queryForObject(
                "SELECT id FROM analysis_session WHERE owner_id = ? AND upload_request_key = ?",
                Long.class, ownerId, key);
    }

    private static int validatePort(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,4}") || Integer.parseInt(value) > 65535) {
            throw new IllegalStateException("JG_MYSQL_IT_PORT must be an integer from 1 to 65535");
        }
        return Integer.parseInt(value);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing isolated test variable: " + name);
        }
        return value;
    }
}
