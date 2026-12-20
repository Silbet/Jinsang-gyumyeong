package com.jinsang.transcript;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jinsang.testing.IsolatedTestDatabase;
import com.jinsang.transcript.stt.SttClient;
import com.jinsang.transcript.stt.SttException;
import com.jinsang.transcript.stt.SttException.ErrorCode;
import com.jinsang.transcript.stt.SttTranscription;
import com.jinsang.transcript.stt.SttUtterance;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TranscriptApiH2Test {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private SttClient sttClient;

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
                    error_code VARCHAR(50) NULL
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
                    created_at TIMESTAMP NOT NULL,
                    UNIQUE (session_id, version_no)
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
    void transcribesAssignsRolesAndConfirmsManualRedactionReview() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "STORED");

        when(sttClient.transcribe(any(byte[].class), eq("audio/webm")))
                .thenReturn(new SttTranscription("ext-tx-1", List.of(
                        new SttUtterance(Speaker.A, "가상 환불 문의입니다.", 0, 1200, new BigDecimal("0.9500")),
                        new SttUtterance(Speaker.B, "가상 영수증 확인 안내입니다.", 1300, 2600, new BigDecimal("0.9100")))));
        doNothing().when(sttClient).deleteExternalTranscript("ext-tx-1");

        MockMultipartFile audio = new MockMultipartFile("audio", "sample.webm", "audio/webm", new byte[] {1, 2, 3});
        mockMvc.perform(multipart("/api/v1/records/{id}/stt", recordId)
                        .file(audio)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.recordId").value(recordId))
                .andExpect(jsonPath("$.versionNo").value(1))
                .andExpect(jsonPath("$.maskState").value("PENDING"))
                .andExpect(jsonPath("$.utterances.length()").value(2))
                .andExpect(jsonPath("$.utterances[0].speaker").value("A"))
                .andExpect(jsonPath("$.utterances[0].origin").value("STT"))
                .andExpect(jsonPath("$.utterances[0].maskMode").value("NONE"));

        verify(sttClient).deleteExternalTranscript("ext-tx-1");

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
                .andExpect(jsonPath("$.contextRedacted").value("가상 매장 계산대에서 발생한 환불 요청 상황"))
                .andExpect(jsonPath("$.utterances.length()").value(3))
                .andExpect(jsonPath("$.utterances[0].seqNo").value(1))
                .andExpect(jsonPath("$.utterances[0].maskMode").value("MANUAL"))
                .andExpect(jsonPath("$.utterances[0].reviewStatus").value("CONFIRMED"))
                .andExpect(jsonPath("$.utterances[1].seqNo").value(2))
                .andExpect(jsonPath("$.utterances[2].seqNo").value(3));
    }

    @Test
    void enforcesAuthenticationSameOriginOwnerIsolationAndValidationGuards() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        AuthenticatedSession intruder = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "STORED");
        long completedId = createSession(owner.memberId(), "COMPLETED");

        when(sttClient.transcribe(any(byte[].class), any()))
                .thenReturn(new SttTranscription("ext-tx-2", List.of(
                        new SttUtterance(Speaker.A, "가상 테스트 문장", 0, 500, new BigDecimal("0.9000")))));
        MockMultipartFile audio = new MockMultipartFile("audio", "sample.webm", "audio/webm", new byte[] {1, 2});
        mockMvc.perform(multipart("/api/v1/records/{id}/stt", recordId)
                        .file(audio)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isCreated());

        // 미인증 요청 거절
        mockMvc.perform(get("/api/v1/records/{id}/transcript", recordId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));

        // 동일 출처 헤더 누락 거절
        mockMvc.perform(put("/api/v1/records/{id}/roles", recordId)
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeSpeaker\":\"A\",\"userSpeaker\":\"A\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REQUEST_ORIGIN_REJECTED"));

        // 타인 소유 기록 접근 거절 (NFR-003)
        mockMvc.perform(get("/api/v1/records/{id}/transcript", recordId)
                        .session(intruder.session()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RECORD_NOT_FOUND"));

        // UNKNOWN 역할 거절
        mockMvc.perform(put("/api/v1/records/{id}/roles", recordId)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeSpeaker\":\"UNKNOWN\",\"userSpeaker\":\"A\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ROLE_MAPPING"));

        // 자동 가림 모드(AUTO) 거절 (수동 가림 전용 정책)
        mockMvc.perform(put("/api/v1/records/{id}/transcript/review", recordId)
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

        // MANUAL 발언에 시간 정보 포함 시 거절 (DB 체크 제약과 일치)
        mockMvc.perform(put("/api/v1/records/{id}/transcript/review", recordId)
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

        // 완료된 기록(COMPLETED)에는 STT 실행 불가
        mockMvc.perform(multipart("/api/v1/records/{id}/stt", completedId)
                        .file(audio)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_RECORD_STATE"));
    }

    @Test
    void mapsUnconfiguredSttToServiceUnavailableAndRecordsErrorCode() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "STORED");

        when(sttClient.transcribe(any(byte[].class), any()))
                .thenThrow(new SttException(ErrorCode.STT_NOT_CONFIGURED, "missing key"));

        MockMultipartFile audio = new MockMultipartFile("audio", "sample.webm", "audio/webm", new byte[] {1, 2});
        mockMvc.perform(multipart("/api/v1/records/{id}/stt", recordId)
                        .file(audio)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("STT_NOT_CONFIGURED"));

        String recordedError = jdbc.queryForObject(
                "SELECT error_code FROM analysis_session WHERE id = ?", String.class, recordId);
        assertThat(recordedError).isEqualTo("STT_NOT_CONFIGURED");
    }

    @Test
    void rejectsEmptyAudioBeforeInvokingExternalStt() throws Exception {
        AuthenticatedSession owner = signUpAndLogin();
        long recordId = createSession(owner.memberId(), "STORED");

        MockMultipartFile emptyAudio = new MockMultipartFile("audio", "empty.webm", "audio/webm", new byte[0]);
        mockMvc.perform(multipart("/api/v1/records/{id}/stt", recordId)
                        .file(emptyAudio)
                        .header("X-Jinsang-Request", "1")
                        .session(owner.session()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EMPTY_AUDIO"));

        verifyNoInteractions(sttClient);
    }

    private AuthenticatedSession signUpAndLogin() throws Exception {
        String email = "transcript-" + UUID.randomUUID() + "@example.invalid";
        String body = "{\"email\":\"" + email + "\",\"password\":\"TestPass123!\"}";
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/members")
                        .header("X-Jinsang-Request", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());
        MvcResult login = mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/sessions")
                                .header("X-Jinsang-Request", "1")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isOk())
                .andReturn();
        Long memberId = jdbc.queryForObject("SELECT id FROM app_user WHERE email = ?", Long.class, email);
        return new AuthenticatedSession(memberId, (MockHttpSession) login.getRequest().getSession(false));
    }

    private long createSession(long ownerId, String status) {
        String key = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO analysis_session
                    (owner_id, upload_request_key, upload_fingerprint, status, current_version, recorded_at, saved_at)
                VALUES (?, ?, ?, ?, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, ownerId, key, "a".repeat(64), status);
        return jdbc.queryForObject(
                "SELECT id FROM analysis_session WHERE owner_id = ? AND upload_request_key = ?",
                Long.class, ownerId, key);
    }

    private record AuthenticatedSession(long memberId, MockHttpSession session) {}
}
