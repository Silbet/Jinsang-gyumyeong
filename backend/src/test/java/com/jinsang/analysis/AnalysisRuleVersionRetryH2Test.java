package com.jinsang.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.analysis.rule.JsonJudgmentRuleRepository;
import com.jinsang.analysis.rule.JudgmentRule;
import com.jinsang.analysis.rule.JudgmentRuleRepository;
import com.jinsang.analysis.rule.JudgmentRuleSet;
import com.jinsang.history.AnalysisSessionRepository;
import com.jinsang.recording.RecordFailure;
import com.jinsang.testing.IsolatedTestDatabase;
import com.jinsang.transcript.TranscriptRevisionRepository;
import com.jinsang.transcript.UtteranceRepository;
import com.jinsang.work.RecordJobLease;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;

@SpringBootTest
@ActiveProfiles("test")
class AnalysisRuleVersionRetryH2Test {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired AnalysisSessionRepository sessions;
    @Autowired TranscriptRevisionRepository revisions;
    @Autowired UtteranceRepository utterances;
    @Autowired PlatformTransactionManager txManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired RecordJobLease leases;

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        IsolatedTestDatabase.pin(registry, "jdbc:h2:mem:jinsang_rule_retry;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", "public", "classpath:db/migration", "none");
    }

    @BeforeEach
    void createMinimalSchema() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS analysis_session (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "owner_id BIGINT NOT NULL, upload_request_key VARCHAR(64) NOT NULL, upload_fingerprint CHAR(64) NOT NULL, "
                + "status VARCHAR(24) NOT NULL, current_version INT NOT NULL DEFAULT 0, recorded_at TIMESTAMP NOT NULL, "
                + "saved_at TIMESTAMP NULL, error_code VARCHAR(50) NULL, job_token CHAR(36) NULL, job_deadline DATETIME(3) NULL)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS transcript_revision (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "session_id BIGINT NOT NULL, version_no INT NOT NULL, base_version INT NULL, request_key VARCHAR(64) NULL, "
                + "request_fingerprint CHAR(64) NULL, user_speaker VARCHAR(8) NULL, employee_speaker VARCHAR(8) NULL, "
                + "context_redacted TEXT NULL, mask_state VARCHAR(16) NOT NULL, confirmed_at TIMESTAMP NULL, "
                + "rule_version VARCHAR(32) NULL, created_at TIMESTAMP NOT NULL)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS utterance (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "revision_id BIGINT NOT NULL, seq_no INT NOT NULL, speaker VARCHAR(8) NOT NULL, redacted_text TEXT NOT NULL, "
                + "origin VARCHAR(16) NOT NULL, review_status VARCHAR(16) NOT NULL, mask_mode VARCHAR(16) NOT NULL, "
                + "start_ms INT NULL, end_ms INT NULL, confidence DECIMAL(5,4) NULL)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS analysis_result (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "session_id BIGINT NOT NULL, revision_id BIGINT NOT NULL, attempt_no INT NOT NULL, "
                + "request_key VARCHAR(64) NOT NULL, request_fingerprint CHAR(64) NOT NULL, status VARCHAR(16) NOT NULL, "
                + "disposition VARCHAR(16) NOT NULL, employee_level VARCHAR(8) NULL, customer_level VARCHAR(8) NULL, "
                + "verdict VARCHAR(8) NULL, summary VARCHAR(500) NULL, empathy_text TEXT NULL, "
                + "assessments_json TEXT NULL, response_json TEXT NULL, missing_context_json TEXT NULL, "
                + "prompt_version VARCHAR(32) NULL, final_session_id BIGINT GENERATED ALWAYS AS "
                + "(CASE WHEN disposition='FINAL' THEN session_id ELSE NULL END))");
        jdbc.execute("CREATE TABLE IF NOT EXISTS analysis_evidence (result_id BIGINT NOT NULL, "
                + "utterance_id BIGINT NOT NULL, revision_id BIGINT NOT NULL, assessment_key VARCHAR(64) NOT NULL)");
        for (String table : List.of("analysis_evidence", "analysis_result", "utterance",
                "transcript_revision", "analysis_session")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    void keepsInitialRuleVersionAcrossTechnicalRetryEvenAfterDefaultVersionChanges() throws Exception {
        JudgmentRuleSet v1 = new JsonJudgmentRuleRepository("v1").getRequiredVersion("v1");
        JudgmentRuleSet v2 = new JudgmentRuleSet("v2", v1.types(), v1.rules().stream()
                .map(r -> new JudgmentRule(r.id(), r.typeId(), r.level(), r.when(), r.except(), r.example(), r.evidenceRefs()))
                .toList());
        SwitchableRuleRepository switchableRepo = new SwitchableRuleRepository(Map.of("v1", v1, "v2", v2), "v1");

        long ownerId = 7L;
        jdbc.update("""
                INSERT INTO analysis_session (id, owner_id, upload_request_key, upload_fingerprint, status, current_version, recorded_at, saved_at)
                VALUES (500, ?, 'retry-key', ?, 'PENDING_REVIEW', 1, CURRENT_TIMESTAMP(3), CURRENT_TIMESTAMP(3))
                """, ownerId, "a".repeat(64));
        jdbc.update("""
                INSERT INTO transcript_revision (id, session_id, version_no, user_speaker, employee_speaker, mask_state, confirmed_at, created_at)
                VALUES (501, 500, 1, 'A', 'A', 'REVIEWED', CURRENT_TIMESTAMP(3), CURRENT_TIMESTAMP(3))
                """, new Object[0]);
        jdbc.update("""
                INSERT INTO utterance (id, revision_id, seq_no, speaker, redacted_text, origin, review_status, mask_mode)
                VALUES (601, 501, 1, 'A', '결제 내역 확인해 드릴게요.', 'STT', 'CONFIRMED', 'NONE'),
                       (602, 501, 2, 'B', '지금 안 해주면 때릴 거야.', 'STT', 'CONFIRMED', 'NONE')
                """);

        String readyV1 = """
                {
                  "status": "READY",
                  "transcriptVersion": 1,
                  "ruleVersion": "v1",
                  "findings": [
                    {"role": "EMPLOYEE", "evidenceIds": [601], "ruleId": "G1", "level": "NONE", "reason": "절차 안내", "impact": null, "alternative": null},
                    {"role": "CUSTOMER", "evidenceIds": [602], "ruleId": "T1", "level": "SEVERE", "reason": "신체 위협", "impact": null, "alternative": null}
                  ],
                  "summary": "신체 위협이 확인되었습니다.",
                  "empathy": "불안하셨겠습니다.",
                  "advice": "안전을 확보하세요.",
                  "example": "위협적인 말씀은 중단해 주세요."
                }
                """;
        String toolCall = """
                {
                  "choices": [{
                    "finish_reason": "tool_calls",
                    "message": {
                      "role": "assistant",
                      "content": null,
                      "tool_calls": [{
                        "id": "call-retry-1",
                        "type": "function",
                        "function": {"name": "getJudgmentRules", "arguments": "{\\"typeIds\\":[\\"PHYSICAL\\"]}"}
                      }]
                    }
                  }]
                }
                """;
        String finalResponse = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":"
                + JSON.writeValueAsString(readyV1) + "}}]}";

        // 1차 시도: v1으로 선점 후 타임아웃 실패
        try (MockServer slowServer = new MockServer(List.of(toolCall), 500L)) {
            SpringAiJudgmentClient slowClient = new SpringAiJudgmentClient(
                    slowServer.endpoint(), "synthetic-key", "synthetic-model",
                    switchableRepo, true, Duration.ofMillis(150));
            AnalysisService firstService = new AnalysisService(
                    sessions, revisions, utterances, slowClient, switchableRepo, txManager, jdbc, JSON, leases);

            assertThatThrownBy(() -> firstService.analyse(ownerId, 500L, 1))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("ANALYSIS_TIMEOUT");
        }
        assertThat(jdbc.queryForObject("SELECT status FROM analysis_session WHERE id = 500", String.class))
                .isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT rule_version FROM transcript_revision WHERE id = 501", String.class))
                .isEqualTo("v1");

        // 서버 기본 규칙 버전을 v2로 변경한 뒤 같은 리비전 재시도 -> 여전히 v1 사용 및 tool-v1 저장
        switchableRepo.switchCurrentVersion("v2");
        try (MockServer okServer = new MockServer(List.of(toolCall, finalResponse), 0L)) {
            SpringAiJudgmentClient retryClient = new SpringAiJudgmentClient(
                    okServer.endpoint(), "synthetic-key", "synthetic-model",
                    switchableRepo, true, Duration.ofSeconds(10));
            AnalysisService retryService = new AnalysisService(
                    sessions, revisions, utterances, retryClient, switchableRepo, txManager, jdbc, JSON, leases);

            String state = retryService.analyse(ownerId, 500L, 1);
            assertThat(state).isEqualTo("COMPLETED");
            assertThat(okServer.recordedRequests()).hasSize(2);

            JsonNode secondReq = JSON.readTree(okServer.recordedRequests().get(1));
            JsonNode toolMessage = secondReq.path("messages").get(3);
            assertThat(toolMessage.path("role").asText()).isEqualTo("tool");
            assertThat(JSON.readTree(toolMessage.path("content").asText()).path("ruleVersion").asText())
                    .isEqualTo("v1");
        }

        assertThat(jdbc.queryForObject("SELECT prompt_version FROM analysis_result WHERE session_id = 500", String.class))
                .isEqualTo("tool-v1");
    }

    private static final class SwitchableRuleRepository implements JudgmentRuleRepository {
        private final Map<String, JudgmentRuleSet> versions;
        private final AtomicReference<String> current;

        private SwitchableRuleRepository(Map<String, JudgmentRuleSet> versions, String initialVersion) {
            this.versions = versions;
            this.current = new AtomicReference<>(initialVersion);
        }

        void switchCurrentVersion(String next) {
            current.set(next);
        }

        @Override
        public String currentVersion() {
            return current.get();
        }

        @Override
        public Optional<JudgmentRuleSet> findByVersion(String ruleVersion) {
            return Optional.ofNullable(versions.get(ruleVersion));
        }
    }

    private static final class MockServer implements AutoCloseable {
        private final HttpServer server;
        private final Queue<String> responses;
        private final List<String> recordedRequests = new CopyOnWriteArrayList<>();

        private MockServer(List<String> responses, long delayMillis) throws IOException {
            this.responses = new ConcurrentLinkedQueue<>(responses);
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.createContext("/v1/chat/completions", exchange -> {
                try (exchange) {
                    recordedRequests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    if (delayMillis > 0L) {
                        Thread.sleep(delayMillis);
                    }
                    String next = this.responses.poll();
                    if (next == null) {
                        exchange.sendResponseHeaders(500, -1);
                        return;
                    }
                    byte[] bytes = next.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });
            this.server.start();
        }

        String endpoint() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
        }

        List<String> recordedRequests() {
            return recordedRequests;
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
