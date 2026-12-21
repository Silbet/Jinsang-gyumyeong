package com.jinsang.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.analysis.Judgment.Level;
import com.jinsang.analysis.JudgmentClient.Conversation;
import com.jinsang.analysis.JudgmentClient.Line;
import com.jinsang.analysis.rule.JsonJudgmentRuleRepository;
import com.jinsang.recording.RecordFailure;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class SpringAiJudgmentClientTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JsonJudgmentRuleRepository ruleRepository = new JsonJudgmentRuleRepository("v1");
    private final Conversation sampleConversation = new Conversation(
            1,
            "EMPLOYEE",
            null,
            List.of(
                    new Line(101L, "CUSTOMER", "환불해 주세요.", "STT"),
                    new Line(102L, "EMPLOYEE", "결제 내역 확인해 드릴게요.", "STT"),
                    new Line(103L, "CUSTOMER", "지금 안 해주면 때릴 거야.", "STT")));

    @Test
    void executesSpringAiToolCallingLoopAndVerifiesServerComputedJudgment() throws Exception {
        String readyJson = """
                {
                  "status": "READY",
                  "transcriptVersion": 1,
                  "ruleVersion": "v1",
                  "findings": [
                    {"role": "customer", "evidenceIds": [101], "ruleId": "G1", "level": "NONE", "reason": "환불을 요청함", "impact": null, "alternative": null},
                    {"role": "employee", "evidenceIds": [102], "ruleId": "G1", "level": "NONE", "reason": "결제 확인을 안내함", "impact": null, "alternative": null},
                    {"role": "customer", "evidenceIds": [103], "ruleId": "T1", "level": "SEVERE", "reason": "직원을 때리겠다고 위협함", "impact": null, "alternative": null}
                  ],
                  "summary": "고객이 환불 요청 과정에서 신체 위해를 예고했습니다.",
                  "empathy": "위협을 들으면 불안할 수 있어요.",
                  "advice": "안전한 거리를 확보하고 주변에 도움을 요청하세요.",
                  "example": "위협적인 말씀은 중단해 주세요. 안전을 위해 응대를 종료하겠습니다."
                }
                """;

        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-1", "{\"typeIds\":[\"COMPENSATION\",\"PHYSICAL\"]}"),
                contentResponse(readyJson)))) {
            SpringAiJudgmentClient client = clientFor(mock);
            Judgment result = client.evaluate(sampleConversation);
            result.validate(sampleConversation);

            assertThat(mock.recordedRequests()).hasSize(2);
            JsonNode firstRequest = JSON.readTree(mock.recordedRequests().get(0));
            assertThat(firstRequest.path("tools").get(0).path("function").path("name").asText())
                    .isEqualTo(JudgmentRuleToolSession.TOOL_NAME);

            JsonNode secondRequest = JSON.readTree(mock.recordedRequests().get(1));
            JsonNode toolMessage = secondRequest.path("messages").get(3);
            assertThat(toolMessage.path("role").asText()).isEqualTo("tool");
            assertThat(toolMessage.path("name").asText()).isEqualTo(JudgmentRuleToolSession.TOOL_NAME);
            assertThat(toolMessage.path("content").asText()).contains("\"T1\"").doesNotContain("evidenceRefs");

            assertThat(result.ruleVersion()).isEqualTo("v1");
            assertThat(result.level("EMPLOYEE")).isEqualTo(Level.NONE);
            assertThat(result.level("CUSTOMER")).isEqualTo(Level.SEVERE);
            assertThat(Judgment.verdict(result.level("EMPLOYEE"), result.level("CUSTOMER"))).isEqualTo("CUSTOMER");
            assertThat(result.findings().get(2).ruleId()).isEqualTo("T1");
            assertThat(result.findings().get(2).type()).isEqualTo("신체 위협·폭력·기물 파손");
        }
    }

    @Test
    void retriesOnceWhenToolCallIsOmittedAndFailsOnSecondOmission() throws Exception {
        String readyJson = """
                {
                  "status": "READY",
                  "transcriptVersion": 1,
                  "ruleVersion": "v1",
                  "findings": [
                    {"role": "employee", "evidenceIds": [102], "ruleId": "G1", "level": "NONE", "reason": "절차 안내", "impact": null, "alternative": null},
                    {"role": "customer", "evidenceIds": [103], "ruleId": "T1", "level": "SEVERE", "reason": "신체 위협", "impact": null, "alternative": null}
                  ],
                  "summary": "요약",
                  "empathy": "공감",
                  "advice": "조언",
                  "example": "예시"
                }
                """;

        // 1차 누락 -> 1회 재요청에서 정상 도구 호출 -> 성공
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                contentResponse(readyJson),
                toolCallResponse("call-2", "{\"typeIds\":[\"PHYSICAL\"]}"),
                contentResponse(readyJson)))) {
            Judgment result = clientFor(mock).evaluate(sampleConversation);
            assertThat(result.level("CUSTOMER")).isEqualTo(Level.SEVERE);
            assertThat(mock.recordedRequests()).hasSize(3);
            assertThat(mock.recordedRequests().get(1)).contains("getJudgmentRules를 한 번 호출");
        }

        // 2회 연속 누락 -> FAILED (INVALID_ANALYSIS)
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                contentResponse(readyJson),
                contentResponse(readyJson)))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
            assertThat(mock.recordedRequests()).hasSize(2);
        }
    }

    @Test
    void rejectsUnqueriedRuleMismatchedLevelDuplicateToolCallsAndManualCitation() throws Exception {
        // 1) 빈 목록([])으로 조회해 일반 규칙만 받았는데 V1 규칙을 인용 -> 차단
        String unqueriedRuleJson = """
                {
                  "status": "READY",
                  "transcriptVersion": 1,
                  "ruleVersion": "v1",
                  "findings": [
                    {"role": "employee", "evidenceIds": [102], "ruleId": "G1", "level": "NONE", "reason": "정상", "impact": null, "alternative": null},
                    {"role": "customer", "evidenceIds": [103], "ruleId": "V1", "level": "CAUTION", "reason": "미조회 규칙", "impact": null, "alternative": null}
                  ],
                  "summary": "요약",
                  "empathy": "공감",
                  "advice": "조언",
                  "example": "예시"
                }
                """;
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-3", "{\"typeIds\":[]}"),
                contentResponse(unqueriedRuleJson)))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
        }

        // 2) 조회한 T1은 SEVERE인데 모델이 CAUTION으로 낮춰 응답 -> 차단
        String mismatchedLevelJson = """
                {
                  "status": "READY",
                  "transcriptVersion": 1,
                  "ruleVersion": "v1",
                  "findings": [
                    {"role": "employee", "evidenceIds": [102], "ruleId": "G1", "level": "NONE", "reason": "정상", "impact": null, "alternative": null},
                    {"role": "customer", "evidenceIds": [103], "ruleId": "T1", "level": "CAUTION", "reason": "등급 불일치", "impact": null, "alternative": null}
                  ],
                  "summary": "요약",
                  "empathy": "공감",
                  "advice": "조언",
                  "example": "예시"
                }
                """;
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-4", "{\"typeIds\":[\"PHYSICAL\"]}"),
                contentResponse(mismatchedLevelJson)))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
        }

        // 3) MANUAL 보완 발언을 녹취 근거로 인용 -> 차단
        Conversation withManual = new Conversation(2, "EMPLOYEE", null, List.of(
                new Line(201L, "EMPLOYEE", "안내했습니다.", "STT"),
                new Line(202L, "CUSTOMER", "직접 추가한 보완 문장", "MANUAL")));
        String manualCitedJson = """
                {
                  "status": "READY",
                  "transcriptVersion": 2,
                  "ruleVersion": "v1",
                  "findings": [
                    {"role": "employee", "evidenceIds": [201], "ruleId": "G1", "level": "NONE", "reason": "정상", "impact": null, "alternative": null},
                    {"role": "customer", "evidenceIds": [202], "ruleId": "G1", "level": "NONE", "reason": "보완 인용", "impact": null, "alternative": null}
                  ],
                  "summary": "요약",
                  "empathy": "공감",
                  "advice": "조언",
                  "example": "예시"
                }
                """;
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-5", "{\"typeIds\":[]}"),
                contentResponse(manualCitedJson)))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(withManual))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
        }

        // 4) 도구 2회 중복 호출 -> 차단
        String validJson = """
                {
                  "status": "READY",
                  "transcriptVersion": 1,
                  "ruleVersion": "v1",
                  "findings": [
                    {"role": "employee", "evidenceIds": [102], "ruleId": "G1", "level": "NONE", "reason": "정상", "impact": null, "alternative": null},
                    {"role": "customer", "evidenceIds": [103], "ruleId": "T1", "level": "SEVERE", "reason": "위협", "impact": null, "alternative": null}
                  ],
                  "summary": "요약",
                  "empathy": "공감",
                  "advice": "조언",
                  "example": "예시"
                }
                """;
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-6a", "{\"typeIds\":[\"PHYSICAL\"]}"),
                toolCallResponse("call-6b", "{\"typeIds\":[\"PHYSICAL\"]}"),
                contentResponse(validJson)))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
        }
    }

    @Test
    void acceptsNeedsInfoAfterValidToolLookupAndRejectsNonHttpsPublicEndpoint() throws Exception {
        String needsInfoJson = """
                {
                  "status": "NEEDS_INFO",
                  "reason": "앞선 할인 조건 안내 여부가 빠졌습니다.",
                  "questions": ["직원이 앞서 어떤 조건을 안내했나요?"]
                }
                """;
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-7", "{\"typeIds\":[\"COMPENSATION\"]}"),
                contentResponse(needsInfoJson)))) {
            Judgment result = clientFor(mock).evaluate(sampleConversation);
            result.validate(sampleConversation);
            assertThat(result.deferred()).isTrue();
            assertThat(result.ruleVersion()).isEqualTo("v1");
            assertThat(result.questions()).containsExactly("직원이 앞서 어떤 조건을 안내했나요?");
        }

        SpringAiJudgmentClient plainHttp = new SpringAiJudgmentClient(
                "http://example.invalid/v1/chat/completions", "key", "gpt-test", ruleRepository, false);
        assertThatThrownBy(() -> plainHttp.evaluate(sampleConversation))
                .isInstanceOf(RecordFailure.class)
                .hasMessage("ANALYSIS_NOT_CONFIGURED");
    }

    private SpringAiJudgmentClient clientFor(MockOpenAiServer server) {
        return new SpringAiJudgmentClient(server.endpoint(), "synthetic-key", "synthetic-model", ruleRepository, true);
    }

    private static String toolCallResponse(String callId, String argumentsJson) throws Exception {
        return """
                {
                  "id": "chatcmpl-tool",
                  "object": "chat.completion",
                  "created": 1700000000,
                  "model": "synthetic-model",
                  "choices": [
                    {
                      "index": 0,
                      "message": {
                        "role": "assistant",
                        "content": null,
                        "tool_calls": [
                          {
                            "id": %s,
                            "type": "function",
                            "function": {
                              "name": "getJudgmentRules",
                              "arguments": %s
                            }
                          }
                        ]
                      },
                      "finish_reason": "tool_calls"
                    }
                  ]
                }
                """.formatted(JSON.writeValueAsString(callId), JSON.writeValueAsString(argumentsJson));
    }

    private static String contentResponse(String contentJson) throws Exception {
        return """
                {
                  "id": "chatcmpl-final",
                  "object": "chat.completion",
                  "created": 1700000001,
                  "model": "synthetic-model",
                  "choices": [
                    {
                      "index": 0,
                      "message": {
                        "role": "assistant",
                        "content": %s
                      },
                      "finish_reason": "stop"
                    }
                  ]
                }
                """.formatted(JSON.writeValueAsString(contentJson));
    }

    private static final class MockOpenAiServer implements AutoCloseable {
        private final HttpServer server;
        private final Queue<String> responses;
        private final List<String> recordedRequests = new CopyOnWriteArrayList<>();

        private MockOpenAiServer(List<String> responses) throws IOException {
            this.responses = new ConcurrentLinkedQueue<>(responses);
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.createContext("/v1/chat/completions", exchange -> {
                try (exchange) {
                    byte[] requestBytes = exchange.getRequestBody().readAllBytes();
                    recordedRequests.add(new String(requestBytes, StandardCharsets.UTF_8));
                    String next = this.responses.poll();
                    if (next == null) {
                        exchange.sendResponseHeaders(500, -1);
                        return;
                    }
                    byte[] responseBytes = next.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, responseBytes.length);
                    exchange.getResponseBody().write(responseBytes);
                }
            });
            this.server.start();
        }

        private String endpoint() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
        }

        private List<String> recordedRequests() {
            return recordedRequests;
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
