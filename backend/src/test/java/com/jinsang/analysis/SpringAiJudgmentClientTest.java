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
import java.time.Duration;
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

        String needsInfoJson = """
                {
                  "status": "NEEDS_INFO",
                  "reason": "앞선 할인 조건 안내 여부가 빠졌습니다.",
                  "questions": ["직원이 앞서 어떤 조건을 안내했나요?"]
                }
                """;
        // NEEDS_INFO 도구 미호출 -> 1회 재요청 후 도구 조회 -> 유보 성공 (요청 3회)
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                contentResponse(needsInfoJson),
                toolCallResponse("call-ni-retry", "{\"typeIds\":[\"COMPENSATION\"]}"),
                contentResponse(needsInfoJson)))) {
            Judgment result = clientFor(mock).evaluate(sampleConversation);
            assertThat(result.deferred()).isTrue();
            assertThat(result.ruleVersion()).isEqualTo("v1");
            assertThat(mock.recordedRequests()).hasSize(3);
            assertThat(mock.recordedRequests().get(1)).contains("getJudgmentRules를 한 번 호출");
        }

        // NEEDS_INFO 2회 연속 도구 미호출 -> FAILED (INVALID_ANALYSIS, 요청 2회)
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                contentResponse(needsInfoJson),
                contentResponse(needsInfoJson)))) {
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

        // 4) 도구 2회 중복 호출 -> 추가 LLM 왕복 없이 즉시 차단
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-6a", "{\"typeIds\":[\"PHYSICAL\"]}"),
                toolCallResponse("call-6b", "{\"typeIds\":[\"PHYSICAL\"]}")))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
            assertThat(mock.recordedRequests()).hasSize(2);
        }

        // 5) 허용되지 않은 typeId / 추가 인자(대본 혼입) / 미등록 도구명 -> 추가 LLM 왕복 없이 즉시 INVALID_ANALYSIS
        for (String response : List.of(
                toolCallResponse("call-bad-type", "{\"typeIds\":[\"UNKNOWN\"]}"),
                toolCallResponse("call-extra-arg", "{\"typeIds\":[\"PHYSICAL\"],\"text\":\"허용되지 않는 필드\"}"),
                namedToolCallResponse("call-unknown-tool", "otherTool", "{\"typeIds\":[]}"))) {
            try (MockOpenAiServer mock = new MockOpenAiServer(List.of(response))) {
                assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                        .isInstanceOf(RecordFailure.class)
                        .hasMessage("INVALID_ANALYSIS");
                assertThat(mock.recordedRequests()).hasSize(1);
            }
        }
    }

    @Test
    void rejectsNonStopFinishReasonEmptyOptionalArraysAndEndpointQueryOrFragment() throws Exception {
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
        // finish_reason != stop 차단
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-len", "{\"typeIds\":[\"PHYSICAL\"]}"),
                contentResponseWithFinishReason(readyJson, "length")))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
        }

        // NEEDS_INFO에 빈 findings 배열 포함 차단
        String needsInfoWithEmptyFindings = """
                {
                  "status": "NEEDS_INFO",
                  "reason": "앞부분 누락",
                  "questions": ["앞서 무엇을 안내했나요?"],
                  "findings": []
                }
                """;
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-ni", "{\"typeIds\":[]}"),
                contentResponse(needsInfoWithEmptyFindings)))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
        }

        // READY에 빈 questions 배열 포함 차단
        String readyWithEmptyQuestions = """
                {
                  "status": "READY",
                  "transcriptVersion": 1,
                  "ruleVersion": "v1",
                  "findings": [
                    {"role": "employee", "evidenceIds": [102], "ruleId": "G1", "level": "NONE", "reason": "절차 안내", "impact": null, "alternative": null},
                    {"role": "customer", "evidenceIds": [101], "ruleId": "G1", "level": "NONE", "reason": "환불 문의", "impact": null, "alternative": null}
                  ],
                  "summary": "요약",
                  "empathy": "공감",
                  "advice": "조언",
                  "example": "예시",
                  "questions": []
                }
                """;
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-rq", "{\"typeIds\":[]}"),
                contentResponse(readyWithEmptyQuestions)))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
        }

        // 쿼리 매개변수·프래그먼트 포함 엔드포인트 차단
        for (String invalidEndpoint : List.of(
                "https://example.invalid/v1/chat/completions?api-version=1",
                "https://example.invalid/v1/chat/completions#section")) {
            SpringAiJudgmentClient client = new SpringAiJudgmentClient(
                    invalidEndpoint, "key", "gpt-test", ruleRepository, false);
            assertThatThrownBy(() -> client.evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("ANALYSIS_NOT_CONFIGURED");
        }
    }

    @Test
    void enforcesSingleTotalTimeoutBudgetAcrossToolCallingRoundTripsAndAcceptsMinimalMobileMockPayload()
            throws Exception {
        // mobile.cjs 형식(최소 필드 응답) 호환 검증
        String minimalToolCall = """
                {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
                  "tool_calls":[{"id":"call-mobile-1","type":"function","function":{"name":"getJudgmentRules","arguments":"{\\"typeIds\\":[]}"}}]}}]}
                """;
        String minimalReady = """
                {"status":"READY","transcriptVersion":1,"ruleVersion":"v1",
                 "summary":"절차 확인","empathy":"차분히 응대했어요.","advice":"안내를 이어가세요.","example":"확인하고 안내드릴게요.",
                 "findings":[
                   {"role":"EMPLOYEE","ruleId":"G1","level":"NONE","evidenceIds":[102],"reason":"안내","impact":null,"alternative":null},
                   {"role":"CUSTOMER","ruleId":"G1","level":"NONE","evidenceIds":[101],"reason":"문의","impact":null,"alternative":null}
                 ]}
                """;
        String minimalFinal = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":"
                + JSON.writeValueAsString(minimalReady) + "}}]}";
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(minimalToolCall, minimalFinal))) {
            Judgment result = clientFor(mock).evaluate(sampleConversation);
            assertThat(result.ruleVersion()).isEqualTo("v1");
            assertThat(Judgment.verdict(result.level("EMPLOYEE"), result.level("CUSTOMER"))).isEqualTo("NEITHER");
        }

        // 2단계 왕복 합산 시간이 단일 예산을 초과하면 504 ANALYSIS_TIMEOUT 반환
        try (MockOpenAiServer slow = new MockOpenAiServer(List.of(
                toolCallResponse("call-slow", "{\"typeIds\":[]}"),
                contentResponse(minimalReady)), 450L)) {
            SpringAiJudgmentClient shortBudget = new SpringAiJudgmentClient(
                    slow.endpoint(), "synthetic-key", "synthetic-model",
                    ruleRepository, true, Duration.ofMillis(700));
            assertThatThrownBy(() -> shortBudget.evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("ANALYSIS_TIMEOUT");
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

    @Test
    void executesStatelessResponsesApiToolCallingLoopAndEnforcesSafetyGuards() throws Exception {
        String readyJson = """
                {
                  "status": "READY",
                  "transcriptVersion": 1,
                  "ruleVersion": "v1",
                  "situationTitle": "카페에서 영수증 없이 환불 요구하며 위협한 고객",
                  "findings": [
                    {"role": "employee", "evidenceIds": [102], "ruleId": "G1", "level": "NONE", "reason": "결제 확인을 안내함", "impact": null, "alternative": null},
                    {"role": "customer", "evidenceIds": [103], "ruleId": "T1", "level": "SEVERE", "reason": "직원을 때리겠다고 위협함", "impact": null, "alternative": null}
                  ],
                  "summary": "고객이 환불 요청 과정에서 신체 위해를 예고했습니다.",
                  "empathy": "위협을 들으면 불안할 수 있어요.",
                  "advice": "안전한 거리를 확보하고 주변에 도움을 요청하세요.",
                  "example": "위협적인 말씀은 중단해 주세요. 안전을 위해 응대를 종료하겠습니다."
                }
                """;

        // 1) 정상 2단계 무상태(store=false) Responses API 루프 검증
        try (MockOpenAiServer mock = new MockOpenAiServer(
                "/gmsapi/api.openai.com/v1/responses",
                List.of(
                        responsesToolCall("call-resp-1", "getJudgmentRules", "{\"typeIds\":[\"PHYSICAL\"]}"),
                        responsesText(readyJson, "completed")))) {
            Judgment result = clientFor(mock).evaluate(sampleConversation);
            result.validate(sampleConversation);
            assertThat(result.situationTitle()).isEqualTo("카페에서 영수증 없이 환불 요구하며 위협한 고객");

            assertThat(mock.recordedRequests()).hasSize(2);
            JsonNode first = JSON.readTree(mock.recordedRequests().get(0));
            assertThat(first.path("model").asText()).isEqualTo("synthetic-model");
            assertThat(first.path("store").asBoolean()).isFalse();
            assertThat(first.has("previous_response_id")).isFalse();
            assertThat(first.path("text").path("format").path("type").asText()).isEqualTo("json_object");
            assertThat(first.path("tools").get(0).path("name").asText()).isEqualTo(JudgmentRuleToolSession.TOOL_NAME);
            assertThat(first.path("input").get(0).path("role").asText()).isEqualTo("developer");
            assertThat(first.path("input").get(1).path("role").asText()).isEqualTo("user");

            JsonNode second = JSON.readTree(mock.recordedRequests().get(1));
            assertThat(second.path("store").asBoolean()).isFalse();
            assertThat(second.has("previous_response_id")).isFalse();
            assertThat(second.path("input").get(2).path("type").asText()).isEqualTo("function_call");
            assertThat(second.path("input").get(2).path("call_id").asText()).isEqualTo("call-resp-1");
            assertThat(second.path("input").get(3).path("type").asText()).isEqualTo("function_call_output");
            assertThat(second.path("input").get(3).path("output").asText())
                    .contains("\"T1\"")
                    .doesNotContain("evidenceRefs");

            assertThat(result.ruleVersion()).isEqualTo("v1");
            assertThat(result.level("EMPLOYEE")).isEqualTo(Level.NONE);
            assertThat(result.level("CUSTOMER")).isEqualTo(Level.SEVERE);
            assertThat(Judgment.verdict(result.level("EMPLOYEE"), result.level("CUSTOMER"))).isEqualTo("CUSTOMER");
        }

        // 2) 도구 호출 누락 시 1회 자동 재요청 후 성공
        try (MockOpenAiServer mock = new MockOpenAiServer(
                "/v1/responses",
                List.of(
                        responsesText(readyJson, "completed"),
                        responsesToolCall("call-resp-retry", "getJudgmentRules", "{\"typeIds\":[\"PHYSICAL\"]}"),
                        responsesText(readyJson, "completed")))) {
            Judgment result = clientFor(mock).evaluate(sampleConversation);
            assertThat(result.level("CUSTOMER")).isEqualTo(Level.SEVERE);
            assertThat(mock.recordedRequests()).hasSize(3);
            assertThat(mock.recordedRequests().get(1)).contains("getJudgmentRules를 한 번 호출");
        }

        // 3) incomplete 상태 응답 차단
        try (MockOpenAiServer mock = new MockOpenAiServer(
                "/v1/responses",
                List.of(
                        responsesToolCall("call-resp-inc", "getJudgmentRules", "{\"typeIds\":[\"PHYSICAL\"]}"),
                        responsesText(readyJson, "incomplete")))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
        }

        // 4) 허용되지 않은 도구명·추가 인자·중복 호출 즉시 차단
        try (MockOpenAiServer mock = new MockOpenAiServer(
                "/v1/responses",
                List.of(responsesToolCall("call-resp-bad", "otherTool", "{\"typeIds\":[]}")))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
            assertThat(mock.recordedRequests()).hasSize(1);
        }
        try (MockOpenAiServer mock = new MockOpenAiServer(
                "/v1/responses",
                List.of(responsesToolCall("call-resp-extra", "getJudgmentRules",
                        "{\"typeIds\":[\"PHYSICAL\"],\"text\":\"extra\"}")))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
            assertThat(mock.recordedRequests()).hasSize(1);
        }
        try (MockOpenAiServer mock = new MockOpenAiServer(
                "/v1/responses",
                List.of(
                        responsesToolCall("call-resp-dup1", "getJudgmentRules", "{\"typeIds\":[\"PHYSICAL\"]}"),
                        responsesToolCall("call-resp-dup2", "getJudgmentRules", "{\"typeIds\":[\"PHYSICAL\"]}")))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("INVALID_ANALYSIS");
            assertThat(mock.recordedRequests()).hasSize(2);
        }

        // 5) 2단계 왕복 합산 시간이 단일 예산을 초과하면 504 ANALYSIS_TIMEOUT 반환
        try (MockOpenAiServer slow = new MockOpenAiServer(
                "/v1/responses",
                List.of(
                        responsesToolCall("call-resp-slow", "getJudgmentRules", "{\"typeIds\":[]}"),
                        responsesText(readyJson, "completed")),
                450L)) {
            SpringAiJudgmentClient shortBudget = new SpringAiJudgmentClient(
                    slow.endpoint(), "synthetic-key", "synthetic-model",
                    ruleRepository, true, Duration.ofMillis(700));
            assertThatThrownBy(() -> shortBudget.evaluate(sampleConversation))
                    .isInstanceOf(RecordFailure.class)
                    .hasMessage("ANALYSIS_TIMEOUT");
        }
    }

    private SpringAiJudgmentClient clientFor(MockOpenAiServer server) {
        return new SpringAiJudgmentClient(server.endpoint(), "synthetic-key", "synthetic-model", ruleRepository, true);
    }

    private static String responsesToolCall(String callId, String toolName, String argumentsJson) throws Exception {
        return """
                {
                  "id": "resp-tool",
                  "object": "response",
                  "status": "completed",
                  "incomplete_details": null,
                  "error": null,
                  "output": [
                    {
                      "type": "reasoning",
                      "id": "rs-1",
                      "summary": []
                    },
                    {
                      "type": "function_call",
                      "id": "fc-1",
                      "call_id": %s,
                      "name": %s,
                      "arguments": %s,
                      "status": "completed"
                    }
                  ]
                }
                """.formatted(
                JSON.writeValueAsString(callId),
                JSON.writeValueAsString(toolName),
                JSON.writeValueAsString(argumentsJson));
    }

    private static String responsesText(String contentJson, String status) throws Exception {
        String incompleteDetails = "incomplete".equals(status) ? "{\"reason\":\"max_output_tokens\"}" : "null";
        return """
                {
                  "id": "resp-final",
                  "object": "response",
                  "status": %s,
                  "incomplete_details": %s,
                  "error": null,
                  "output": [
                    {
                      "type": "message",
                      "id": "msg-1",
                      "role": "assistant",
                      "status": "completed",
                      "content": [
                        {
                          "type": "output_text",
                          "text": %s
                        }
                      ]
                    }
                  ]
                }
                """.formatted(
                JSON.writeValueAsString(status),
                incompleteDetails,
                JSON.writeValueAsString(contentJson));
    }

    @Test
    void verifiesPrimaryEvidenceQuotesAndContextEvidenceIdsWithSafeQuoteFallback() throws Exception {
        var repeatedQuoteConversation = new Conversation(
                1,
                "EMPLOYEE",
                null,
                List.of(
                        new Line(101L, "CUSTOMER", "환불해 주세요. 환불해 주세요.", "STT"),
                        new Line(102L, "EMPLOYEE", "죄송하지만 할인은 어렵습니다.", "STT"),
                        new Line(103L, "CUSTOMER", "저 단골인데요. 그냥 천 원만 빼달라니까요.", "STT"),
                        new Line(104L, "EMPLOYEE", "직접 적은 메모", "MANUAL")));

        // 1) 정상 quote + 상대방 맥락 ID는 보존되고, 원문 불일치/모호한 quote는 null로 폴백된다.
        String readyJson = """
                {
                  "status": "READY",
                  "transcriptVersion": 1,
                  "ruleVersion": "v1",
                  "findings": [
                    {"role": "employee", "evidenceIds": [102], "primaryEvidence": [], "contextEvidenceIds": [], "ruleId": "G1", "level": "NONE", "reason": "정가 안내", "impact": null, "alternative": null},
                    {"role": "customer", "evidenceIds": [101, 103],
                     "primaryEvidence": [
                       {"turnId": 103, "quote": "그냥 천 원만 빼달라니까요."},
                       {"turnId": 101, "quote": "환불해 주세요."}
                     ],
                     "contextEvidenceIds": [102],
                     "ruleId": "T1", "level": "SEVERE", "reason": "거절 후 반복 요구", "impact": null, "alternative": null}
                  ],
                  "summary": "요약",
                  "empathy": "공감",
                  "advice": "조언",
                  "example": "예시"
                }
                """;
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-p1", "{\"typeIds\":[\"PHYSICAL\"]}"),
                contentResponse(readyJson)))) {
            Judgment result = clientFor(mock).evaluate(repeatedQuoteConversation);
            var customerFinding = result.findings().get(1);
            assertThat(customerFinding.primaryEvidence()).containsExactly(
                    new Judgment.PrimaryEvidence(103L, "그냥 천 원만 빼달라니까요."),
                    new Judgment.PrimaryEvidence(101L, null));
            assertThat(customerFinding.contextEvidenceIds()).containsExactly(102L);
        }

        // 2) 원문에 없는 quote는 실패시키지 않고 null로 폴백한다.
        String mismatchedQuoteJson = """
                {
                  "status": "READY",
                  "transcriptVersion": 1,
                  "ruleVersion": "v1",
                  "findings": [
                    {"role": "employee", "evidenceIds": [102], "ruleId": "G1", "level": "NONE", "reason": "안내", "impact": null, "alternative": null},
                    {"role": "customer", "evidenceIds": [103],
                     "primaryEvidence": [{"turnId": 103, "quote": "존재하지 않는 문구"}],
                     "ruleId": "T1", "level": "SEVERE", "reason": "위협", "impact": null, "alternative": null}
                  ],
                  "summary": "요약",
                  "empathy": "공감",
                  "advice": "조언",
                  "example": "예시"
                }
                """;
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-p2", "{\"typeIds\":[\"PHYSICAL\"]}"),
                contentResponse(mismatchedQuoteJson)))) {
            Judgment result = clientFor(mock).evaluate(repeatedQuoteConversation);
            assertThat(result.findings().get(1).primaryEvidence())
                    .containsExactly(new Judgment.PrimaryEvidence(103L, null));
        }

        // 3) MANUAL 발언을 contextEvidenceIds에 넣거나 evidenceIds 밖 ID를 primaryEvidence에 넣으면 차단한다.
        String manualContextJson = """
                {
                  "status": "READY",
                  "transcriptVersion": 1,
                  "ruleVersion": "v1",
                  "findings": [
                    {"role": "employee", "evidenceIds": [102], "ruleId": "G1", "level": "NONE", "reason": "안내", "impact": null, "alternative": null},
                    {"role": "customer", "evidenceIds": [103],
                     "contextEvidenceIds": [104],
                     "ruleId": "T1", "level": "SEVERE", "reason": "위협", "impact": null, "alternative": null}
                  ],
                  "summary": "요약",
                  "empathy": "공감",
                  "advice": "조언",
                  "example": "예시"
                }
                """;
        try (MockOpenAiServer mock = new MockOpenAiServer(List.of(
                toolCallResponse("call-p3", "{\"typeIds\":[\"PHYSICAL\"]}"),
                contentResponse(manualContextJson)))) {
            assertThatThrownBy(() -> clientFor(mock).evaluate(repeatedQuoteConversation))
                    .isInstanceOf(RecordFailure.class).hasMessage("INVALID_ANALYSIS");
        }
    }

    private static String toolCallResponse(String callId, String argumentsJson) throws Exception {
        return namedToolCallResponse(callId, "getJudgmentRules", argumentsJson);
    }

    private static String namedToolCallResponse(String callId, String toolName, String argumentsJson) throws Exception {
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
                              "name": %s,
                              "arguments": %s
                            }
                          }
                        ]
                      },
                      "finish_reason": "tool_calls"
                    }
                  ]
                }
                """.formatted(
                JSON.writeValueAsString(callId),
                JSON.writeValueAsString(toolName),
                JSON.writeValueAsString(argumentsJson));
    }

    private static String contentResponse(String contentJson) throws Exception {
        return contentResponseWithFinishReason(contentJson, "stop");
    }

    private static String contentResponseWithFinishReason(String contentJson, String finishReason) throws Exception {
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
                      "finish_reason": %s
                    }
                  ]
                }
                """.formatted(JSON.writeValueAsString(contentJson), JSON.writeValueAsString(finishReason));
    }

    private static final class MockOpenAiServer implements AutoCloseable {
        private final HttpServer server;
        private final String path;
        private final Queue<String> responses;
        private final List<String> recordedRequests = new CopyOnWriteArrayList<>();

        private MockOpenAiServer(List<String> responses) throws IOException {
            this("/v1/chat/completions", responses, 0L);
        }

        private MockOpenAiServer(List<String> responses, long delayMillis) throws IOException {
            this("/v1/chat/completions", responses, delayMillis);
        }

        private MockOpenAiServer(String path, List<String> responses) throws IOException {
            this(path, responses, 0L);
        }

        private MockOpenAiServer(String path, List<String> responses, long delayMillis) throws IOException {
            this.path = path;
            this.responses = new ConcurrentLinkedQueue<>(responses);
            this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.server.createContext(path, exchange -> {
                try (exchange) {
                    byte[] requestBytes = exchange.getRequestBody().readAllBytes();
                    recordedRequests.add(new String(requestBytes, StandardCharsets.UTF_8));
                    if (delayMillis > 0L) {
                        Thread.sleep(delayMillis);
                    }
                    String next = this.responses.poll();
                    if (next == null) {
                        exchange.sendResponseHeaders(500, -1);
                        return;
                    }
                    byte[] responseBytes = next.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, responseBytes.length);
                    exchange.getResponseBody().write(responseBytes);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });
            this.server.start();
        }

        private String endpoint() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + path;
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
