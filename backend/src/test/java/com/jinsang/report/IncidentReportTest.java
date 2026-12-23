package com.jinsang.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

class IncidentReportTest {
    private final MockHttpServletRequest ownerReq = new MockHttpServletRequest("GET", "/api/v1/records/1/report");
    private final MockHttpServletRequest otherReq = new MockHttpServletRequest("GET", "/api/v1/records/1/report");
    private final MockHttpServletRequest anonReq = new MockHttpServletRequest("GET", "/api/v1/records/1/report");
    private JdbcTemplate db;
    private IncidentReportController controller;

    @BeforeEach
    void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:report_" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        db.execute("CREATE TABLE app_user(id BIGINT PRIMARY KEY, status VARCHAR(16))");
        db.execute("CREATE TABLE analysis_session(id BIGINT PRIMARY KEY, owner_id BIGINT, status VARCHAR(24),"
                + " current_version INT, recorded_at TIMESTAMP, saved_at TIMESTAMP)");
        db.execute("CREATE TABLE audio_asset(id BIGINT PRIMARY KEY, session_id BIGINT, status VARCHAR(16))");
        db.execute("CREATE TABLE recorded_audio_blob(audio_asset_id BIGINT PRIMARY KEY, stt_consent_at TIMESTAMP)");
        db.execute("CREATE TABLE transcript_revision(id BIGINT PRIMARY KEY, session_id BIGINT, version_no INT,"
                + " employee_speaker VARCHAR(8), context_redacted VARCHAR(1000), mask_state VARCHAR(16), confirmed_at TIMESTAMP)");
        db.execute("CREATE TABLE utterance(id BIGINT PRIMARY KEY, revision_id BIGINT, seq_no INT, speaker VARCHAR(8),"
                + " redacted_text VARCHAR(1000), origin VARCHAR(16), review_status VARCHAR(16), start_ms INT, end_ms INT)");
        db.execute("CREATE TABLE analysis_result(id BIGINT PRIMARY KEY, session_id BIGINT, final_session_id BIGINT,"
                + " revision_id BIGINT, status VARCHAR(16), disposition VARCHAR(16), verdict VARCHAR(16),"
                + " employee_level VARCHAR(16), customer_level VARCHAR(16), summary VARCHAR(500),"
                + " prompt_version VARCHAR(32), assessments_json VARCHAR(4000), response_json VARCHAR(2000),"
                + " missing_context_json VARCHAR(2000))");

        db.update("INSERT INTO app_user VALUES (10, 'ACTIVE'), (20, 'ACTIVE')");
        // 1: COMPLETED record with SEVERE customer verbal abuse, deleted audio, and manual context.
        db.update("INSERT INTO analysis_session VALUES (1, 10, 'COMPLETED', 1, TIMESTAMP '2026-12-23 05:32:00', TIMESTAMP '2026-12-23 05:35:00')");
        db.update("INSERT INTO transcript_revision VALUES (101, 1, 1, 'A', '결제 대기 줄이 길었던 상황', 'REVIEWED', TIMESTAMP '2026-12-23 05:36:00')");
        db.update("INSERT INTO utterance VALUES "
                + "(1001, 101, 1, 'B', '지금 당장 환불 안 해주면 가만 안 둬요.', 'STT', 'CONFIRMED', 1200, 4800),"
                + "(1002, 101, 2, 'A', '영수증 확인 후 규정대로 안내해 드리겠습니다.', 'STT', 'CONFIRMED', 5000, 8900),"
                + "(1003, 101, 3, 'B', '말귀 못 알아듣는 [가림]이네.', 'CORRECTED', 'CONFIRMED', 9200, 12100)");
        db.update("INSERT INTO analysis_result VALUES (201, 1, 1, 101, 'SUCCEEDED', 'FINAL', 'CUSTOMER', 'NONE', 'SEVERE',"
                + " '환불 요구 과정에서 고객의 강한 폭언과 위협 표현이 확인되었어요.', 'tool-v1',"
                + " '[{\"role\":\"CUSTOMER\",\"level\":\"SEVERE\",\"type\":\"폭언·모욕\",\"evidenceIds\":[1001,1003],"
                + "\"reason\":\"상대를 향한 강한 위협과 모욕 표현\",\"ruleId\":\"V2\"},"
                + "{\"role\":\"EMPLOYEE\",\"level\":\"NONE\",\"type\":null,\"evidenceIds\":[1002],"
                + "\"reason\":\"규정에 따른 통상적인 절차 안내\",\"ruleId\":\"G1\"}]',"
                + " '{\"advice\":\"안전 거리를 확보하고 관리자에게 즉시 공유하세요.\",\"example\":\"안전상 응대가 어려워 담당자를 연결해 드리겠습니다.\"}', NULL)");

        // 2: NEEDS_INFO deferred record with active audio.
        db.update("INSERT INTO analysis_session VALUES (2, 10, 'NEEDS_INFO', 1, TIMESTAMP '2026-12-23 06:00:00', TIMESTAMP '2026-12-23 06:01:00')");
        db.update("INSERT INTO audio_asset VALUES (301, 2, 'ACTIVE')");
        db.update("INSERT INTO recorded_audio_blob VALUES (301, TIMESTAMP '2026-12-23 06:01:00')");
        db.update("INSERT INTO transcript_revision VALUES (102, 2, 1, 'A', NULL, 'REVIEWED', TIMESTAMP '2026-12-23 06:02:00')");
        db.update("INSERT INTO utterance VALUES (1010, 102, 1, 'B', '이거 환불해 주세요.', 'STT', 'CONFIRMED', 0, 1500),"
                + "(1011, 102, 2, 'A', '규정상 확인이 필요합니다.', 'MANUAL', 'CONFIRMED', NULL, NULL)");
        db.update("INSERT INTO analysis_result VALUES (202, 2, NULL, 102, 'SUCCEEDED', 'DEFERRED', NULL, NULL, NULL, NULL,"
                + " 'tool-v1', NULL, NULL, '{\"reason\":\"앞선 안내 내용이 누락됐어요.\",\"questions\":[\"이전 할인 안내가 있었나요?\"]}')");

        // 3: STORED (not yet analyzed)
        db.update("INSERT INTO analysis_session VALUES (3, 10, 'STORED', 0, TIMESTAMP '2026-12-23 07:00:00', TIMESTAMP '2026-12-23 07:01:00')");

        // 4: LIMIT_REACHED deferred record (2 supplements exhausted)
        db.update("INSERT INTO analysis_session VALUES (4, 10, 'LIMIT_REACHED', 3, TIMESTAMP '2026-12-23 06:30:00', TIMESTAMP '2026-12-23 06:31:00')");
        db.update("INSERT INTO transcript_revision VALUES (104, 4, 3, 'A', NULL, 'REVIEWED', TIMESTAMP '2026-12-23 06:35:00')");
        db.update("INSERT INTO utterance VALUES (1020, 104, 1, 'B', '설명 좀 해 주세요.', 'STT', 'CONFIRMED', 0, 1200),"
                + "(1021, 104, 2, 'A', '잠시만 기다려 주세요.', 'STT', 'CONFIRMED', 1300, 2500)");
        db.update("INSERT INTO analysis_result VALUES (204, 4, NULL, 104, 'SUCCEEDED', 'DEFERRED', NULL, NULL, NULL, NULL,"
                + " 'tool-v1', NULL, NULL, '{\"reason\":\"전후 경위가 여전히 부족해요.\",\"questions\":[\"이전 통화 내역이 있나요?\"]}')");

        var auth = mock(SessionAuth.class);
        when(auth.authenticatedMemberId(ownerReq)).thenReturn(Optional.of(10L));
        when(auth.authenticatedMemberId(otherReq)).thenReturn(Optional.of(20L));
        when(auth.authenticatedMemberId(anonReq)).thenReturn(Optional.empty());

        var fixedClock = Clock.fixed(Instant.parse("2026-12-23T08:00:00Z"), ZoneOffset.UTC);
        var service = new IncidentReportService(db, new ObjectMapper(), fixedClock);
        controller = new IncidentReportController(auth, service);
    }

    @Test
    void buildsStructuredSafetyReportSeparatingVerifiedUtterancesFromAiInterpretation() {
        var response = controller.report("1", ownerReq);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var report = response.getBody();
        assertThat(report).isNotNull();
        assertThat(report.reportStatus()).isEqualTo("FINAL");
        assertThat(report.safetyMode()).isTrue();
        assertThat(report.hasAudio()).isFalse();
        assertThat(report.incidentTypes()).containsExactly("폭언·모욕");
        assertThat(report.verdict()).isEqualTo("CUSTOMER");
        assertThat(report.keyUtterances()).hasSize(3);
        assertThat(report.keyUtterances().get(0).role()).isEqualTo("CUSTOMER");
        assertThat(report.keyUtterances().get(0).startMs()).isEqualTo(1200);
        assertThat(report.keyUtterances().get(0).origin()).isEqualTo("STT");
        assertThat(report.keyUtterances().get(2).origin()).isEqualTo("CORRECTED");
        assertThat(report.employeeResponses()).hasSize(1);
        assertThat(report.employeeResponses().get(0).redactedText()).contains("영수증 확인");
        assertThat(report.userContextNote()).isEqualTo("결제 대기 줄이 길었던 상황");
        assertThat(report.followUpChecks())
                .anyMatch(s -> s.contains("현장 안전 확보"))
                .anyMatch(s -> s.contains("수정한 발언"))
                .anyMatch(s -> s.contains("원본 녹음 파일이 삭제"));
        assertThat(report.disclaimer()).contains("참고 자료");
    }

    @Test
    void buildsDeferredReportWithoutFabricatingVerdict() {
        var report = controller.report("2", ownerReq).getBody();
        assertThat(report).isNotNull();
        assertThat(report.reportStatus()).isEqualTo("DEFERRED");
        assertThat(report.verdict()).isNull();
        assertThat(report.employeeLevel()).isNull();
        assertThat(report.hasAudio()).isTrue();
        assertThat(report.incidentTypes()).containsExactly("판단 유보 (추가 확인 후 유형 확정)");
        assertThat(report.aiSummary()).contains("앞선 안내 내용이 누락");
        assertThat(report.followUpChecks())
                .anyMatch(s -> s.contains("이전 할인 안내가 있었나요?"))
                .anyMatch(s -> s.contains("직접 추가"));

        var limited = controller.report("4", ownerReq).getBody();
        assertThat(limited).isNotNull();
        assertThat(limited.reportStatus()).isEqualTo("DEFERRED");
        assertThat(limited.transcriptVersion()).isEqualTo(3);
        assertThat(limited.followUpChecks())
                .anyMatch(s -> s.contains("보완 횟수(2회)"))
                .anyMatch(s -> s.contains("이전 통화 내역이 있나요?"));
    }

    @Test
    void rejectsUnauthorizedOtherMemberInvalidIdAndUnanalyzedRecord() {
        assertThatThrownBy(() -> controller.report("1", anonReq)).hasMessage("AUTH_REQUIRED");
        assertThatThrownBy(() -> controller.report("abc", ownerReq)).hasMessage("INVALID_RECORD_ID");
        assertThatThrownBy(() -> controller.report("1", otherReq)).hasMessage("RECORD_NOT_FOUND");
        assertThatThrownBy(() -> controller.report("3", ownerReq))
                .isInstanceOf(RecordFailure.class)
                .hasMessage("REPORT_NOT_READY");
    }
}
