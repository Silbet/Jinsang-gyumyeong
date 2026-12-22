package com.jinsang.transcript;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jinsang.testing.IsolatedTestDatabase;
import com.jinsang.analysis.Judgment;
import com.jinsang.analysis.JudgmentClient;
import com.jinsang.transcript.audio.AudioStorage;
import com.jinsang.transcript.audio.StoredAudio;
import com.jinsang.transcript.stt.SttClient;
import com.jinsang.transcript.stt.SttException;
import com.jinsang.transcript.stt.SttException.ErrorCode;
import com.jinsang.transcript.stt.SttTranscription;
import com.jinsang.transcript.stt.SttUtterance;
import com.jinsang.work.RecordJobLease;
import com.jinsang.work.RecordJobLease.Phase;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TranscriptApiH2Test {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TranscriptService transcripts;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RecordJobLease leases;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private AudioStorage audioStorage;

    @MockitoBean
    private SttClient sttClient;

    @MockitoBean
    private JudgmentClient judgments;

    @DynamicPropertySource
    static void configureH2(DynamicPropertyRegistry registry) {
        IsolatedTestDatabase.pin(registry,
                "jdbc:h2:mem:jinsang_transcript_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", "public", "classpath:db/migration", "none");
    }

    @BeforeEach
    void createSyntheticTables() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS app_user (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    email VARCHAR(254) UNIQUE,
                    password_hash VARCHAR(255) NOT NULL,
                    status VARCHAR(16) NOT NULL
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS analysis_session (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    owner_id BIGINT NOT NULL,
                    upload_request_key VARCHAR(64) NOT NULL,
                    upload_fingerprint CHAR(64) NOT NULL,
                    status VARCHAR(24) NOT NULL,
                    current_version INT NOT NULL DEFAULT 0,
                    recorded_at TIMESTAMP NOT NULL,
                    saved_at TIMESTAMP NULL,
                    error_code VARCHAR(50) NULL,
                    job_token CHAR(36) NULL,
                    job_deadline DATETIME(3) NULL
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS transcript_revision (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    session_id BIGINT NOT NULL,
                    version_no INT NOT NULL,
                    user_speaker VARCHAR(8) NULL,
                    employee_speaker VARCHAR(8) NULL,
                    context_redacted TEXT NULL,
                    mask_state VARCHAR(16) NOT NULL,
                    confirmed_at TIMESTAMP NULL,
                    rule_version VARCHAR(32) NULL,
                    created_at TIMESTAMP NOT NULL,
                    base_version INT NULL,
                    request_key VARCHAR(64) NULL,
                    request_fingerprint CHAR(64) NULL,
                    UNIQUE (session_id, version_no),
                    UNIQUE (session_id, request_key)
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS utterance (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    revision_id BIGINT NOT NULL,
                    seq_no INT NOT NULL,
                    speaker VARCHAR(8) NOT NULL,
                    redacted_text TEXT NOT NULL,
                    origin VARCHAR(16) NOT NULL,
                    review_status VARCHAR(16) NOT NULL,
                    mask_mode VARCHAR(16) NOT NULL,
                    start_ms INT NULL,
                    end_ms INT NULL,
                    confidence DECIMAL(5,4) NULL,
                    UNIQUE (revision_id, seq_no)
                )
                """);
    }

    @Test
    void reviewsLongDialogueAndDerivesOriginOnlyFromTheCurrentRevision() throws Exception {
        var owner = signUpAndLogin();
        long id = createSession(owner.memberId(), "STORED", 0);
        var lines = java.util.stream.IntStream.range(0, 301)
                .mapToObj(i -> new SttUtterance(i % 2 == 0 ? Speaker.A : Speaker.B,
                        "합성 발언 " + i, i * 1700, i * 1700 + 1000, BigDecimal.ONE)).toList();
        when(audioStorage.loadOriginalAudio(id))
                .thenReturn(Optional.of(new StoredAudio(new byte[] {1}, "audio/webm")));
        when(sttClient.transcribe(any(), any())).thenReturn(new SttTranscription("long", lines));
        var original = transcripts.transcribeAndStore(owner.memberId(), id).transcript().utterances();
        var turns = new java.util.ArrayList<ReviewTranscriptRequest.TurnInput>();
        for (var line : original) {
            turns.add(new ReviewTranscriptRequest.TurnInput(
                    line.seqNo() == 2 ? Speaker.A : line.speaker(),
                    line.seqNo() == 1 ? "수정한 문구" : line.redactedText(),
                    UtteranceOrigin.STT, MaskMode.NONE, line.startMs(), line.endMs(), line.confidence(), line.id()));
        }
        var request = new ReviewTranscriptRequest(Speaker.A, Speaker.B, null, turns);
        turns.add(new ReviewTranscriptRequest.TurnInput(Speaker.B, "추가", UtteranceOrigin.STT,
                MaskMode.NONE, null, null, null, Long.MAX_VALUE));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> transcripts.confirmReview(owner.memberId(), id, request))
                .isInstanceOf(TranscriptDomainException.class).hasMessage("Unknown source utterance");
        turns.remove(turns.size() - 1);
        var result = transcripts.confirmReview(owner.memberId(), id, request);
        assertThat(result.utterances()).hasSize(301);
        assertThat(result.utterances().get(0).origin()).isEqualTo(UtteranceOrigin.CORRECTED);
        assertThat(result.utterances().get(1).origin()).isEqualTo(UtteranceOrigin.CORRECTED);
        assertThat(result.utterances().get(2).origin()).isEqualTo(UtteranceOrigin.STT);
        assertThat(transcripts.confirmReview(owner.memberId(), id, request).utterances())
                .isEqualTo(result.utterances());
    }

    @Test
    void rejectsOversizedTranscriptionBeforePublishingAnUnreviewableDraft() throws Exception {
        var owner = signUpAndLogin();
        long id = createSession(owner.memberId(), "STORED", 0);
        when(audioStorage.loadOriginalAudio(id))
                .thenReturn(Optional.of(new StoredAudio(new byte[] {1}, "audio/webm")));
        var tooMany = java.util.Collections.nCopies(TranscriptService.MAX_TURNS + 1,
                new SttUtterance(Speaker.A, "합성 발언", 0, 100, null));
        when(sttClient.transcribe(any(), any())).thenReturn(new SttTranscription("oversize", tooMany));
        mockMvc.perform(post("/api/v1/records/{id}/stt", id).session(owner.session())
                .header("X-Jinsang-Request", "1")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("REVIEW_TOO_LONG"));
        assertThat(jdbc.queryForObject("SELECT status FROM analysis_session WHERE id=?", String.class, id))
                .isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transcript_revision WHERE session_id=?", Integer.class, id))
                .isZero();
        verify(sttClient).deleteExternalTranscript("oversize");
    }

    @Test
    void transcribesOnceReusesOnRetryAndConfirmsManualRedactionWithoutLeavingRawVersion() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "STORED", 0);

        when(audioStorage.loadOriginalAudio(recordId))
                .thenReturn(Optional.of(new StoredAudio(new byte[] {1, 2, 3}, "audio/webm")));
        when(sttClient.transcribe(any(byte[].class), eq("audio/webm")))
                .thenReturn(new SttTranscription("ext-tx-1", List.of(
                        new SttUtterance(Speaker.A, "가상 원문 연락처 포함 발언", 0, 1200, new BigDecimal("0.9500")),
                        new SttUtterance(Speaker.B, "가상 영수증 확인 안내입니다.", 1300, 2600, new BigDecimal("0.9100")))));
        doNothing().when(sttClient).deleteExternalTranscript("ext-tx-1");

        // 최초 STT 요청 -> 201 Created, PENDING_REVIEW 전환
        mockMvc.perform(post("/api/v1/records/{id}/stt", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.recordId").value(recordId))
                .andExpect(jsonPath("$.sessionStatus").value("PENDING_REVIEW"))
                .andExpect(jsonPath("$.versionNo").value(1))
                .andExpect(jsonPath("$.maskState").value("PENDING"))
                .andExpect(jsonPath("$.utterances.length()").value(2));

        // 응답 유실 재전송 -> 외부 STT 추가 호출 없이 기존 v1 대본 재사용 (200 OK)
        mockMvc.perform(post("/api/v1/records/{id}/stt", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionNo").value(1))
                .andExpect(jsonPath("$.sessionStatus").value("PENDING_REVIEW"));

        verify(sttClient, times(1)).transcribe(any(byte[].class), eq("audio/webm"));
        verify(sttClient, times(1)).deleteExternalTranscript("ext-tx-1");

        mockMvc.perform(get("/api/v1/records/{id}/transcript", recordId)
                        .session(owner.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.utterances[1].redactedText").value("가상 영수증 확인 안내입니다."));

        mockMvc.perform(put("/api/v1/records/{id}/roles", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeSpeaker\":\"B\",\"userSpeaker\":\"B\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeSpeaker").value("B"))
                .andExpect(jsonPath("$.customerSpeaker").value("A"))
                .andExpect(jsonPath("$.userSpeaker").value("B"));

        mockMvc.perform(put("/api/v1/records/{id}/transcript/review", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "employeeSpeaker": "B",
                                  "userSpeaker": "B",
                                  "contextRedacted": "가상 매장 계산대에서 발생한 환불 요청 상황",
                                  "turns": [
                                    {
                                      "speaker": "A",
                                      "redactedText": "가상 환불 문의이고 연락처는 [가림]입니다.",
                                      "origin": "CORRECTED",
                                      "maskMode": "MANUAL",
                                      "startMs": 0,
                                      "endMs": 600,
                                      "confidence": 0.95
                                    },
                                    {
                                      "speaker": "A",
                                      "redactedText": "분할된 두 번째 가상 문장입니다.",
                                      "origin": "CORRECTED",
                                      "maskMode": "NONE",
                                      "startMs": 601,
                                      "endMs": 1200,
                                      "confidence": 0.95
                                    },
                                    {
                                      "speaker": "B",
                                      "redactedText": "가상 영수증 확인 안내입니다.",
                                      "origin": "STT",
                                      "maskMode": "NONE",
                                      "startMs": 1300,
                                      "endMs": 2600,
                                      "confidence": 0.91
                                    }
                                  ]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maskState").value("REVIEWED"))
                .andExpect(jsonPath("$.confirmedAt").isNotEmpty())
                .andExpect(jsonPath("$.utterances.length()").value(3));

        // 버전은 단 1건만 존재하며 가림 전 원문이 DB에 남지 않음을 검증
        Integer revisionCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM transcript_revision WHERE session_id = ?", Integer.class, recordId);
        Integer rawLeftoverCount = jdbc.queryForObject("""
                SELECT COUNT(*) FROM utterance u
                JOIN transcript_revision r ON u.revision_id = r.id
                WHERE r.session_id = ? AND u.redacted_text LIKE '%원문 연락처%'
                """, Integer.class, recordId);
        assertThat(revisionCount).isEqualTo(1);
        assertThat(rawLeftoverCount).isZero();
    }

    @Test
    void blocksConcurrentSttWhenRecordIsAlreadyTranscribing() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "TRANSCRIBING", 0);

        mockMvc.perform(post("/api/v1/records/{id}/stt", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STT_IN_PROGRESS"));

        verifyNoInteractions(audioStorage, sttClient);
    }

    @Test
    void deletesExternalTranscriptWhenDatabaseSaveFailsAndPreservesOriginalError() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "STORED", 0);

        when(audioStorage.loadOriginalAudio(recordId))
                .thenReturn(Optional.of(new StoredAudio(new byte[] {1, 2, 3}, "audio/webm")));
        when(sttClient.transcribe(any(byte[].class), eq("audio/webm"))).thenAnswer(invocation -> {
            // 외부 전사 진행 중 기록이 삭제 중 상태로 전환되어 DB 저장이 실패하는 상황 재현
            jdbc.update("UPDATE analysis_session SET status = 'DELETING' WHERE id = ?", recordId);
            return new SttTranscription("ext-save-fail", List.of(
                    new SttUtterance(Speaker.A, "저장 실패 시 정리 테스트", 0, 500, new BigDecimal("0.9000"))));
        });
        doNothing().when(sttClient).deleteExternalTranscript("ext-save-fail");

        mockMvc.perform(post("/api/v1/records/{id}/stt", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RECORD_NOT_FOUND"));

        verify(sttClient, times(1)).deleteExternalTranscript("ext-save-fail");
    }

    @Test
    void enforcesAuthOwnerIsolationAndBlocksOverwriteInNeedsInfoOrNonReviewStates() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        AuthenticatedSession intruder = signUpAndLogin();
        long pendingReviewId = createSession(owner.memberId(), "STORED", 0);
        long completedId = createSession(owner.memberId(), "COMPLETED", 1);

        when(audioStorage.loadOriginalAudio(pendingReviewId))
                .thenReturn(Optional.of(new StoredAudio(new byte[] {1, 2}, "audio/webm")));
        when(sttClient.transcribe(any(byte[].class), any()))
                .thenReturn(new SttTranscription("ext-tx-2", List.of(
                        new SttUtterance(Speaker.A, "가상 테스트 문장", 0, 500, new BigDecimal("0.9000")))));
        mockMvc.perform(post("/api/v1/records/{id}/stt", pendingReviewId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isCreated());

        // 미인증 요청 거절
        mockMvc.perform(get("/api/v1/records/{id}/transcript", pendingReviewId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));

        // 동일 출처 헤더 누락 거절
        mockMvc.perform(put("/api/v1/records/{id}/roles", pendingReviewId)
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeSpeaker\":\"A\",\"userSpeaker\":\"A\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REQUEST_ORIGIN_REJECTED"));

        // 타인 소유 기록 접근 거절 (NFR-003)
        mockMvc.perform(get("/api/v1/records/{id}/transcript", pendingReviewId)
                        .session(intruder.session()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RECORD_NOT_FOUND"));

        // UNKNOWN 역할 거절
        mockMvc.perform(put("/api/v1/records/{id}/roles", pendingReviewId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeSpeaker\":\"UNKNOWN\",\"userSpeaker\":\"A\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ROLE_MAPPING"));

        // 자동 가림 모드(AUTO) 거절 (수동 가림 전용 정책)
        mockMvc.perform(put("/api/v1/records/{id}/transcript/review", pendingReviewId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "employeeSpeaker": "A",
                                  "userSpeaker": "A",
                                  "turns": [
                                    {"speaker": "A", "redactedText": "가상 문장", "origin": "CORRECTED", "maskMode": "AUTO"}
                                  ]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_MASK_MODE"));

        // MANUAL 발언에 시간 정보 포함 시 거절
        mockMvc.perform(put("/api/v1/records/{id}/transcript/review", pendingReviewId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "employeeSpeaker": "A",
                                  "userSpeaker": "A",
                                  "turns": [
                                    {"speaker": "A", "redactedText": "추가 발언", "origin": "MANUAL", "maskMode": "NONE", "startMs": 0, "endMs": 100}
                                  ]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_UTTERANCE"));

        // NEEDS_INFO 상태에서는 최초 검토 API로 기존 버전을 덮어쓸 수 없음
        jdbc.update("UPDATE analysis_session SET status = 'NEEDS_INFO' WHERE id = ?", pendingReviewId);
        mockMvc.perform(put("/api/v1/records/{id}/transcript/review", pendingReviewId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "employeeSpeaker": "A",
                                  "userSpeaker": "A",
                                  "turns": [
                                    {"speaker": "A", "redactedText": "덮어쓰기 시도", "origin": "CORRECTED", "maskMode": "NONE"}
                                  ]
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRANSCRIPT_LOCKED"));

        // 완료된 기록(COMPLETED)에는 새 STT 실행 불가 (기존 버전 없는 COMPLETED 예외 케이스)
        jdbc.update("UPDATE analysis_session SET current_version = 0 WHERE id = ?", completedId);
        mockMvc.perform(post("/api/v1/records/{id}/stt", completedId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_RECORD_STATE"));
    }

    @Test
    void marksFailedWhenSttUnconfiguredOrAudioMissingAndAllowsRetryAfterFailure() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "STORED", 0);

        // 1) 원본 미존재 시 외부 STT 호출 없이 404 + FAILED 기록
        when(audioStorage.loadOriginalAudio(recordId)).thenReturn(Optional.empty());
        mockMvc.perform(post("/api/v1/records/{id}/stt", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AUDIO_NOT_FOUND"));
        verifyNoInteractions(sttClient);
        assertThat(jdbc.queryForObject("SELECT status FROM analysis_session WHERE id = ?", String.class, recordId))
                .isEqualTo("FAILED");

        // 2) FAILED 상태에서 재시도 시 API 키 미설정 -> 503 + error_code 기록
        when(audioStorage.loadOriginalAudio(recordId))
                .thenReturn(Optional.of(new StoredAudio(new byte[] {9, 8}, "audio/webm")));
        when(sttClient.transcribe(any(byte[].class), any()))
                .thenThrow(new SttException(ErrorCode.STT_NOT_CONFIGURED, "missing key"));
        mockMvc.perform(post("/api/v1/records/{id}/stt", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("STT_NOT_CONFIGURED"));

        assertThat(jdbc.queryForObject("SELECT error_code FROM analysis_session WHERE id = ?", String.class, recordId))
                .isEqualTo("STT_NOT_CONFIGURED");
    }

    @Test
    void allowsUpToTwoSupplementsOnNeedsInfoPreservesRevisionsAndRejectsInvalidIds() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "STORED", 0);

        mockMvc.perform(get("/api/v1/records/not-a-number/transcript"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mockMvc.perform(post("/api/v1/records/not-a-number/supplements")
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REQUEST_ORIGIN_REJECTED"));
        mockMvc.perform(get("/api/v1/records/0/transcript").session(owner.session()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RECORD_ID"));
        mockMvc.perform(get("/api/v1/records/01/transcript").session(owner.session()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RECORD_ID"));
        mockMvc.perform(get("/api/v1/records/not-a-number/transcript").session(owner.session()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RECORD_ID"));

        when(audioStorage.loadOriginalAudio(recordId))
                .thenReturn(Optional.of(new StoredAudio(new byte[] {1, 2, 3}, "audio/webm")));
        when(sttClient.transcribe(any(byte[].class), eq("audio/webm")))
                .thenReturn(new SttTranscription("ext-sup-1", List.of(
                        new SttUtterance(Speaker.A, "초기 직원 발언", 0, 1000, new BigDecimal("0.9200")),
                        new SttUtterance(Speaker.B, "초기 고객 발언", 1100, 2000, new BigDecimal("0.9100")))));
        doNothing().when(sttClient).deleteExternalTranscript("ext-sup-1");

        mockMvc.perform(post("/api/v1/records/{id}/stt", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/api/v1/records/{id}/transcript/review", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "employeeSpeaker": "A",
                                  "userSpeaker": "A",
                                  "turns": [
                                    {"speaker": "A", "redactedText": "초기 직원 발언", "origin": "STT", "maskMode": "NONE"},
                                    {"speaker": "B", "redactedText": "초기 고객 발언", "origin": "STT", "maskMode": "NONE"}
                                  ]
                                }
                                """))
                .andExpect(status().isOk());

        // PENDING_REVIEW 상태에서는 보완 API 호출 불가 & 키/기준버전 누락 거절
        String supplement1 = """
                {
                  "baseVersion": 1,
                  "employeeSpeaker": "A",
                  "userSpeaker": "A",
                  "contextRedacted": "환불 규정을 먼저 안내한 직후 상황",
                  "turns": [
                    {"speaker": "A", "redactedText": "초기 직원 발언", "origin": "STT", "maskMode": "NONE"},
                    {"speaker": "B", "redactedText": "초기 고객 발언", "origin": "STT", "maskMode": "NONE"},
                    {"speaker": "A", "redactedText": "영수증 확인을 먼저 안내드렸습니다.", "origin": "MANUAL", "maskMode": "NONE"}
                  ]
                }
                """;
        String key1 = UUID.randomUUID().toString();
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .header("Idempotency-Key", key1)
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement1.replace("\"baseVersion\": 1,", "")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .header("Idempotency-Key", key1)
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUPPLEMENT_NOT_ALLOWED"));

        // NEEDS_INFO 전환 후 1차 보완 (v2 생성, v1 보존)
        jdbc.update("UPDATE analysis_session SET status = 'NEEDS_INFO' WHERE id = ?", recordId);
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .header("Idempotency-Key", key1)
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement1))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.versionNo").value(2))
                .andExpect(jsonPath("$.maskState").value("REVIEWED"))
                .andExpect(jsonPath("$.utterances.length()").value(3));

        // 동일 키·내용 재전송은 200 OK로 기존 v2 재사용, 동일 키 다른 내용은 409 SUPPLEMENT_CONFLICT, 지나간 기준 버전은 409 SUPPLEMENT_VERSION_MISMATCH
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .header("Idempotency-Key", key1)
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionNo").value(2));
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .header("Idempotency-Key", key1)
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement1.replace("직후 상황", "다른 상황")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUPPLEMENT_CONFLICT"));
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement1.replace("직후 상황", "지연된 v1 보완")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUPPLEMENT_VERSION_MISMATCH"));

        // v2 분석이 다시 NEEDS_INFO가 된 뒤에도 예전 v1 보완 요청이 v3를 소진하지 않음을 검증
        jdbc.update("UPDATE analysis_session SET status = 'NEEDS_INFO' WHERE id = ?", recordId);
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .header("Idempotency-Key", key1)
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionNo").value(2));
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUPPLEMENT_VERSION_MISMATCH"));
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM transcript_revision WHERE session_id = ?", Integer.class, recordId))
                .isEqualTo(2);

        // 기준 버전 2로 2차 보완 (v3 생성)
        String key2 = UUID.randomUUID().toString();
        String supplement2 = supplement1
                .replace("\"baseVersion\": 1,", "\"baseVersion\": 2,")
                .replace("직후 상황", "2차 보완 관찰 사실");
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .header("Idempotency-Key", key2)
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement2))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.versionNo").value(3));

        // v1, v2, v3 모두 보존되며 3차 보완은 한도 초과 거절 (단, v3의 동일 키 재전송은 200 반환)
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM transcript_revision WHERE session_id = ?", Integer.class, recordId))
                .isEqualTo(3);
        jdbc.update("UPDATE analysis_session SET status = 'LIMIT_REACHED' WHERE id = ?", recordId);
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .header("Idempotency-Key", key2)
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionNo").value(3));
        mockMvc.perform(post("/api/v1/records/{id}/supplements", recordId)
                        .header("X-Jinsang-Request", "1")
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(supplement2.replace("\"baseVersion\": 2,", "\"baseVersion\": 3,")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUPPLEMENT_LIMIT_REACHED"));
    }

    @Test
    void recoverCrashedSttAndIgnoreExpiredCallbacksBeforeRetry() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "TRANSCRIBING", 0);
        jdbc.update("""
                UPDATE analysis_session SET job_token=?, job_deadline=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3))
                WHERE id=?
                """, UUID.randomUUID().toString(), recordId);
        when(audioStorage.loadOriginalAudio(recordId))
                .thenReturn(Optional.of(new StoredAudio(new byte[] {1, 2, 3}, "audio/webm")));
        var neutral = List.of(new SttUtterance(Speaker.A, "가상 음성 안내", 0, 500, null));
        when(sttClient.transcribe(any(byte[].class), eq("audio/webm"))).thenAnswer(invocation -> {
            jdbc.update("UPDATE analysis_session SET job_deadline=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE id=?",
                    recordId);
            return new SttTranscription("fixture-expired", neutral);
        }).thenReturn(new SttTranscription("fixture-success", neutral));

        String path = "/api/v1/records/" + recordId + "/stt";
        mockMvc.perform(post(path).header("X-Jinsang-Request", "1").session(owner.session()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STT_JOB_EXPIRED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transcript_revision WHERE session_id=?",
                Integer.class, recordId)).isZero();
        mockMvc.perform(post(path).header("X-Jinsang-Request", "1").session(owner.session()))
                .andExpect(status().isCreated());
        mockMvc.perform(post(path).header("X-Jinsang-Request", "1").session(owner.session()))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transcript_revision WHERE session_id=?",
                Integer.class, recordId)).isEqualTo(1);
        verify(sttClient).deleteExternalTranscript("fixture-expired");
        verify(sttClient).deleteExternalTranscript("fixture-success");
        verify(sttClient, times(2)).transcribe(any(byte[].class), eq("audio/webm"));
    }

    @Test
    void expiredAnalysisReturnsNoResultAndExplicitRetrySavesOneDeferredResult() throws Exception {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS analysis_result (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY, session_id BIGINT NOT NULL, revision_id BIGINT NOT NULL,
                    attempt_no INT NOT NULL, request_key VARCHAR(64), request_fingerprint CHAR(64),
                    status VARCHAR(16), disposition VARCHAR(16), missing_context_json TEXT,
                    prompt_version VARCHAR(32), UNIQUE (session_id, attempt_no))
                """);
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "PROCESSING", 1);
        jdbc.update("""
                UPDATE analysis_session SET job_token=?, job_deadline=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3))
                WHERE id=?
                """, UUID.randomUUID().toString(), recordId);
        jdbc.update("""
                INSERT INTO transcript_revision
                    (session_id,version_no,user_speaker,employee_speaker,mask_state,confirmed_at,created_at)
                VALUES (?,1,'A','A','REVIEWED',CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))
                """, recordId);
        long revision = jdbc.queryForObject("SELECT id FROM transcript_revision WHERE session_id=?", Long.class, recordId);
        jdbc.update("""
                INSERT INTO utterance (revision_id,seq_no,speaker,redacted_text,origin,review_status,mask_mode)
                VALUES (?,1,'A','가상 안내','CORRECTED','CONFIRMED','MANUAL'),
                       (?,2,'B','가상 응답','CORRECTED','CONFIRMED','MANUAL')
                """, revision, revision);
        Judgment deferred = new Judgment("NEEDS_INFO", null, null, null, null, null, "맥락 부족", List.of("어떤 안내였나요?"));
        when(judgments.evaluate(any())).thenAnswer(invocation -> {
            jdbc.update("UPDATE analysis_session SET job_deadline=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE id=?",
                    recordId);
            return deferred;
        }).thenReturn(deferred);

        String path = "/api/v1/records/" + recordId + "/analyses";
        String v1 = "{\"versionNo\":1}";
        mockMvc.perform(post(path).header("X-Jinsang-Request", "1").session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON).content(v1))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ANALYSIS_JOB_EXPIRED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM analysis_result WHERE session_id=?",
                Integer.class, recordId)).isZero();
        mockMvc.perform(post(path).header("X-Jinsang-Request", "1").session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON).content(v1))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NEEDS_INFO"));
        mockMvc.perform(post(path).header("X-Jinsang-Request", "1").session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON).content(v1))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NEEDS_INFO"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM analysis_result WHERE session_id=?",
                Integer.class, recordId)).isEqualTo(1);
        verify(judgments, times(2)).evaluate(any());
    }

    @Test
    void rejectsStaleOrInvalidAnalysisVersionWithoutCallingProviderAndAllowsCurrentVersion() throws Exception {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS analysis_result (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY, session_id BIGINT NOT NULL, revision_id BIGINT NOT NULL,
                    attempt_no INT NOT NULL, request_key VARCHAR(64), request_fingerprint CHAR(64),
                    status VARCHAR(16), disposition VARCHAR(16), missing_context_json TEXT,
                    prompt_version VARCHAR(32), UNIQUE (session_id, attempt_no))
                """);
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "PENDING_REVIEW", 2);
        jdbc.update("""
                INSERT INTO transcript_revision
                    (session_id,version_no,user_speaker,employee_speaker,mask_state,confirmed_at,created_at)
                VALUES (?,1,'A','A','REVIEWED',CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3)),
                       (?,2,'A','A','REVIEWED',CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))
                """, recordId, recordId);
        long rev2 = jdbc.queryForObject(
                "SELECT id FROM transcript_revision WHERE session_id=? AND version_no=2", Long.class, recordId);
        jdbc.update("""
                INSERT INTO utterance (revision_id,seq_no,speaker,redacted_text,origin,review_status,mask_mode)
                VALUES (?,1,'A','보완된 직원 발언','CORRECTED','CONFIRMED','MANUAL'),
                       (?,2,'B','보완된 고객 발언','STT','CONFIRMED','NONE')
                """, rev2, rev2);

        String path = "/api/v1/records/" + recordId + "/analyses";
        // 출처·인증·ID 검증이 본문 파싱보다 먼저 실행됨
        mockMvc.perform(post(path).session(owner.session()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("REQUEST_ORIGIN_REJECTED"));
        mockMvc.perform(post(path).header("X-Jinsang-Request", "1"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mockMvc.perform(post("/api/v1/records/01/analyses").header("X-Jinsang-Request", "1").session(owner.session()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_RECORD_ID"));

        // 버전 누락·타입 불일치·범위 초과 거절 (외부 호출 0회)
        mockMvc.perform(post(path).header("X-Jinsang-Request", "1").session(owner.session()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        for (String badBody : List.of("{}", "{\"versionNo\":\"2\"}", "{\"versionNo\":0}", "{\"versionNo\":4}",
                "{\"versionNo\":2,\"extra\":true}")) {
            mockMvc.perform(post(path).header("X-Jinsang-Request", "1").session(owner.session())
                            .contentType(MediaType.APPLICATION_JSON).content(badBody))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }

        // 뒤처진 화면의 v1 분석 요청은 외부 호출 0회로 거절
        mockMvc.perform(post(path).header("X-Jinsang-Request", "1").session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"versionNo\":1}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ANALYSIS_VERSION_MISMATCH"));
        verifyNoInteractions(judgments);

        // 최신 v2 요청은 정상 분석
        when(judgments.evaluate(any())).thenAnswer(invocation -> {
            JudgmentClient.Conversation input = invocation.getArgument(0);
            assertThat(input.version()).isEqualTo(2);
            return new Judgment("NEEDS_INFO", null, null, null, null, null, "맥락 부족", List.of("추가 확인 질문"));
        });
        mockMvc.perform(post(path).header("X-Jinsang-Request", "1").session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"versionNo\":2}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NEEDS_INFO"));
        verify(judgments, times(1)).evaluate(any());

        // v2 분석 완료 뒤에도 뒤처진 v1 요청은 여전히 409 거절, 외부 호출 증가 없음
        mockMvc.perform(post(path).header("X-Jinsang-Request", "1").session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"versionNo\":1}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ANALYSIS_VERSION_MISMATCH"));
        verify(judgments, times(1)).evaluate(any());
    }

    @Test
    void activeGenerationIsBusyAndExpiredGenerationCannotOverwriteCurrentOwnerRetry() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        long id = createSession(owner.memberId(), "STORED", 0);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        var previous = tx.execute(s -> leases.start(owner.memberId(), id, Phase.TRANSCRIPTION));
        assertThat(previous).isNotNull();
        mockMvc.perform(post("/api/v1/records/{id}/stt", id)
                .header("X-Jinsang-Request", "1").session(owner.session()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STT_IN_PROGRESS"));
        verifyNoInteractions(sttClient);
        jdbc.update("UPDATE analysis_session SET job_deadline=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3)) WHERE id=?",
                id);
        var current = tx.execute(s -> {
            leases.recover(owner.memberId(), id);
            return leases.start(owner.memberId(), id, Phase.TRANSCRIPTION);
        });
        assertThat(current.generation()).isNotEqualTo(previous.generation());
        leases.fail(previous, "TRANSCRIPT_SAVE_FAILED");
        Boolean oldPublished = tx.execute(s -> leases.publish(previous, "PENDING_REVIEW"));
        assertThat(oldPublished).isFalse();
        assertThat(leases.canStartProvider(current)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM analysis_session WHERE id=?", String.class, id))
                .isEqualTo("TRANSCRIBING");
    }

    @Test
    void allowsDeletingNoiseSttTurnInsertingOpeningManualTurnAndBatchMaskingInInitialReview() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "STORED", 0);

        when(audioStorage.loadOriginalAudio(recordId))
                .thenReturn(Optional.of(new StoredAudio(new byte[] {1, 2, 3}, "audio/webm")));
        when(sttClient.transcribe(any(byte[].class), eq("audio/webm")))
                .thenReturn(new SttTranscription("ext-tx-clean", List.of(
                        new SttUtterance(Speaker.UNKNOWN, "옆 테이블 배경 잡음입니다.", 0, 400, new BigDecimal("0.4200")),
                        new SttUtterance(Speaker.A, "김가상님 주문 확인해 드릴게요.", 500, 1400, new BigDecimal("0.9600")),
                        new SttUtterance(Speaker.B, "네 김가상 맞아요, 확인 부탁해요.", 1500, 2500, new BigDecimal("0.9400")))));
        doNothing().when(sttClient).deleteExternalTranscript("ext-tx-clean");

        var initial = transcripts.transcribeAndStore(owner.memberId(), recordId).transcript().utterances();
        long staffTurnId = initial.get(1).id();
        long customerTurnId = initial.get(2).id();

        String body = """
                {
                  "employeeSpeaker": "A",
                  "userSpeaker": "A",
                  "contextRedacted": "[가림] 고객 환불 문의 직전 상황",
                  "turns": [
                    {
                      "sourceTurnId": null,
                      "speaker": "B",
                      "redactedText": "녹음 시작 전에 영수증을 먼저 건넸어요.",
                      "origin": "MANUAL",
                      "maskMode": "NONE",
                      "startMs": null,
                      "endMs": null,
                      "confidence": null
                    },
                    {
                      "sourceTurnId": %d,
                      "speaker": "A",
                      "redactedText": "[가림]님 주문 확인해 드릴게요.",
                      "origin": "CORRECTED",
                      "maskMode": "MANUAL",
                      "startMs": 500,
                      "endMs": 1400,
                      "confidence": 0.96
                    },
                    {
                      "sourceTurnId": %d,
                      "speaker": "B",
                      "redactedText": "네 [가림] 맞아요, 확인 부탁해요.",
                      "origin": "CORRECTED",
                      "maskMode": "MANUAL",
                      "startMs": 1500,
                      "endMs": 2500,
                      "confidence": 0.94
                    }
                  ]
                }
                """.formatted(staffTurnId, customerTurnId);

        mockMvc.perform(put("/api/v1/records/{id}/transcript/review", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maskState").value("REVIEWED"))
                .andExpect(jsonPath("$.utterances.length()").value(3))
                .andExpect(jsonPath("$.utterances[0].origin").value("MANUAL"))
                .andExpect(jsonPath("$.utterances[0].startMs").isEmpty())
                .andExpect(jsonPath("$.utterances[1].origin").value("CORRECTED"))
                .andExpect(jsonPath("$.utterances[1].maskMode").value("MANUAL"))
                .andExpect(jsonPath("$.utterances[2].origin").value("CORRECTED"))
                .andExpect(jsonPath("$.utterances[2].maskMode").value("MANUAL"));

        Integer leftover = jdbc.queryForObject("""
                SELECT COUNT(*) FROM utterance u
                JOIN transcript_revision r ON u.revision_id = r.id
                WHERE r.session_id = ? AND (u.redacted_text LIKE '%김가상%' OR u.redacted_text LIKE '%배경 잡음%')
                """, Integer.class, recordId);
        assertThat(leftover).isZero();
    }

    private AuthenticatedSession signUpAndLogin() throws Exception {
        String email = "transcript-" + UUID.randomUUID() + "@example.invalid";
        String body = "{\"email\":\"" + email + "\",\"password\":\"TestPass123!\"}";
        mockMvc.perform(post("/api/v1/members")
                        .header("X-Jinsang-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());
        MvcResult login = mockMvc.perform(post("/api/v1/sessions")
                        .header("X-Jinsang-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        Long memberId = jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class, email);
        return new AuthenticatedSession(memberId, (MockHttpSession) login.getRequest().getSession(false));
    }

    private long createSession(long ownerId, String status, int currentVersion) {
        String key = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO analysis_session
                    (owner_id, upload_request_key, upload_fingerprint, status, current_version, recorded_at, saved_at)
                VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, ownerId, key, "a".repeat(64), status, currentVersion);
        return jdbc.queryForObject(
                "SELECT id FROM analysis_session WHERE owner_id = ? AND upload_request_key = ?",
                Long.class, ownerId, key);
    }

    private record AuthenticatedSession(long memberId, MockHttpSession session) {}
}
