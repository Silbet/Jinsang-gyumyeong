package com.jinsang.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpServletRequest;

class SimulatorTest {
    private final ObjectMapper json = new ObjectMapper();
    private final MockHttpServletRequest validReq = new MockHttpServletRequest("POST", "/api/v1/simulator/turn");
    private final MockHttpServletRequest anonReq = new MockHttpServletRequest("POST", "/api/v1/simulator/turn");
    private final MockHttpServletRequest crossOriginReq = new MockHttpServletRequest("POST", "/api/v1/simulator/turn");

    private SessionAuth auth;
    private SimulatorCatalog catalog;
    private SimulatorController controller;

    @BeforeEach
    void setup() {
        auth = mock(SessionAuth.class);
        when(auth.authenticatedMemberId(validReq)).thenReturn(Optional.of(55L));
        when(auth.authenticatedMemberId(anonReq)).thenReturn(Optional.empty());
        when(auth.authenticatedMemberId(crossOriginReq)).thenReturn(Optional.of(55L));
        when(auth.isSameOriginMutation(validReq)).thenReturn(true);
        when(auth.isSameOriginMutation(anonReq)).thenReturn(true);
        when(auth.isSameOriginMutation(crossOriginReq)).thenReturn(false);

        catalog = new SimulatorCatalog(json);
        var client = new OpenAiSimulatorClient(json, "", "", "", "");
        controller = new SimulatorController(auth, new SimulatorService(catalog, client));
    }

    @Test
    void lists8ScenariosAcross4WorkplacesAnd3DifficultiesAlignedWithRulesV1() throws Exception {
        var res = controller.scenarios(validReq);
        assertThat(res.getHeaders().getCacheControl()).isEqualTo("no-store");
        var body = res.getBody();
        assertThat(body).isNotNull();
        assertThat(body.engine()).isEqualTo("RULE_GUIDE");
        assertThat(body.workplaces()).hasSize(4);
        assertThat(body.difficulties()).hasSize(3);
        assertThat(body.scenarios()).hasSize(8);
        assertThat(body.disclaimer()).contains("100% 가상");

        JsonNode rulesRoot;
        try (InputStream in = new ClassPathResource("judgment/rules-v1.json").getInputStream()) {
            rulesRoot = json.readTree(in);
        }
        Set<String> validRules = new HashSet<>();
        for (JsonNode rule : rulesRoot.path("rules")) {
            validRules.add(rule.path("id").asText());
        }
        for (var sc : body.scenarios()) {
            assertThat(sc.personaCode()).matches("^[A-D]0[1-8]$");
            assertThat(sc.personaName()).isNotBlank();
            assertThat(sc.ruleIds()).isNotEmpty();
            assertThat(validRules).containsAll(sc.ruleIds());
            assertThat(sc.initialSuggestions()).hasSize(3);
        }
    }

    @Test
    void playsMultiTurnWithDynamicTensionAndEvaluatesSession() {
        var opening = catalog.findByCode("SIM-CAFE-01").orElseThrow().openingLine();

        // Escalating emotional reply raises tension
        var badTurn = controller.turn(new SimulatorService.TurnRequest(
                "SIM-CAFE-01",
                List.of(new SimulatorService.TurnInput("CUSTOMER", opening)),
                "말귀를 못 알아들으시네요, 그냥 나가세요!",
                55,
                true), validReq).getBody();
        assertThat(badTurn).isNotNull();
        assertThat(badTurn.customerMood()).isEqualTo("ESCALATED");
        assertThat(badTurn.tensionDelta()).isPositive();
        assertThat(badTurn.nextTension()).isGreaterThan(55);
        assertThat(badTurn.turnCoaching()).isNotBlank();
        assertThat(badTurn.suggestedReplies()).hasSize(3);

        // Calm boundary + alternative lowers tension strongly
        var goodTurn = controller.turn(new SimulatorService.TurnRequest(
                "SIM-CAFE-01",
                List.of(new SimulatorService.TurnInput("CUSTOMER", opening)),
                "죄송한데 절반 이상 드신 음료는 매장 기준상 환불이 안 돼요. 대신 샷 추가는 바로 해드릴까요?",
                55,
                true), validReq).getBody();
        assertThat(goodTurn).isNotNull();
        assertThat(goodTurn.tensionDelta()).isNegative();
        assertThat(goodTurn.nextTension()).isLessThan(55);
        assertThat(goodTurn.customerMood()).isIn("CALMED", "RESOLVED");

        // Evaluate completed conversation
        var eval = controller.evaluate(new SimulatorService.EvaluateRequest(
                "SIM-CAFE-01",
                List.of(
                        new SimulatorService.TurnInput("CUSTOMER", opening),
                        new SimulatorService.TurnInput("EMPLOYEE", "죄송한데 절반 이상 드신 음료는 매장 기준상 환불이 안 돼요. 대신 샷 추가는 바로 해드릴까요?"),
                        new SimulatorService.TurnInput("CUSTOMER", goodTurn.customerReply())),
                goodTurn.nextTension(),
                true), validReq).getBody();
        assertThat(eval).isNotNull();
        assertThat(eval.score()).isBetween(60, 100);
        assertThat(eval.grade()).isIn("S", "A", "B");
        assertThat(eval.goodExpressions()).isNotEmpty();
        assertThat(eval.improvements()).isNotEmpty();
        assertThat(eval.ruleIds()).contains("P1");
    }

    @Test
    void usesLightModelAndParsesStrictOpenAiTurnAndEvaluationJson() throws Exception {
        var client = new OpenAiSimulatorClient(json, "https://api.example.invalid/v1/responses", "k", "gpt-4.1", "");
        assertThat(client.isAiConfigured()).isTrue();
        assertThat(client.engineMode()).isEqualTo("AI_LIGHT");
        assertThat(client.activeModel()).isEqualTo("gpt-4.1-mini");
        assertThat(client.fallbackModel()).isEqualTo("gpt-4.1");

        var explicit = new OpenAiSimulatorClient(json, "https://api.example.invalid/v1/chat/completions", "k", "gpt-5", "gpt-5-nano");
        assertThat(explicit.activeModel()).isEqualTo("gpt-5-nano");
        assertThat(explicit.fallbackModel()).isEmpty();

        var turnRoot = json.readTree("""
                {"status":"completed","output":[{"role":"assistant","content":[{"type":"output_text","text":
                 "{\\"customerReply\\":\\"그럼 샷만 추가해 주세요.\\",\\"customerMood\\":\\"CALMED\\",\\"tensionDelta\\":-25,\\"turnCoaching\\":\\"기준과 대안을 잘 말했어요.\\",\\"suggestedReplies\\":[\\"바로 넣어드릴게요.\\",\\"얼음도 조절해 드릴까요?\\",\\"확인해 드릴게요.\\"],\\"resolved\\":true}"}]}]}
                """);
        var parsedTurn = client.parseTurnJson(client.extractModelText(turnRoot, true));
        assertThat(parsedTurn.engine()).isEqualTo("AI_LIGHT");
        assertThat(parsedTurn.customerMood()).isEqualTo("CALMED");
        assertThat(parsedTurn.resolved()).isTrue();
        assertThat(parsedTurn.suggestedReplies()).hasSize(3);

        var evalRoot = json.readTree("""
                {"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":
                 "{\\"score\\":91,\\"grade\\":\\"S\\",\\"outcome\\":\\"RESOLVED\\",\\"summary\\":\\"차분히 잘 정리했어요.\\",\\"goodExpressions\\":[\\"대안 제시\\"],\\"improvements\\":[{\\"original\\":\\"안 돼요\\",\\"issue\\":\\"이유 보강\\",\\"betterPhrase\\":\\"매장 기준상 환불은 안 돼요.\\"}],\\"keyTakeaway\\":\\"기준과 대안을 같이 말하세요.\\"}"}}]}
                """);
        var parsedEval = client.parseEvaluationJson(client.extractModelText(evalRoot, false));
        assertThat(parsedEval.score()).isEqualTo(91);
        assertThat(parsedEval.grade()).isEqualTo("S");
        assertThat(parsedEval.improvements()).hasSize(1);

        assertThatThrownBy(() -> client.parseTurnJson("{\"customerMood\":\"BAD\"}"))
                .isInstanceOf(RecordFailure.class)
                .hasMessage("INVALID_SIMULATOR_RESPONSE");
        assertThatThrownBy(() -> client.parseEvaluationJson("not-json"))
                .isInstanceOf(RecordFailure.class)
                .hasMessage("INVALID_SIMULATOR_RESPONSE");
    }

    @Test
    void enforcesAuthSameOriginAndInputValidation() {
        assertThatThrownBy(() -> controller.scenarios(anonReq)).hasMessage("AUTH_REQUIRED");
        assertThatThrownBy(() -> controller.turn(new SimulatorService.TurnRequest(
                "SIM-CAFE-01", List.of(), "안녕하세요", 55, true), crossOriginReq))
                .hasMessage("REQUEST_ORIGIN_REJECTED");
        assertThatThrownBy(() -> controller.turn(new SimulatorService.TurnRequest(
                "SIM-CAFE-01", List.of(), "안녕하세요", 55, false), validReq))
                .hasMessage("INVALID_SIMULATOR_INPUT");
        assertThatThrownBy(() -> controller.turn(new SimulatorService.TurnRequest(
                "SIM-UNKNOWN", List.of(), "안녕하세요", 55, true), validReq))
                .hasMessage("INVALID_SIMULATOR_INPUT");
        assertThatThrownBy(() -> controller.turn(new SimulatorService.TurnRequest(
                "SIM-CAFE-01", List.of(), "아", 55, true), validReq))
                .hasMessage("INVALID_SIMULATOR_INPUT");
        assertThatThrownBy(() -> controller.evaluate(new SimulatorService.EvaluateRequest(
                "SIM-CAFE-01", List.of(new SimulatorService.TurnInput("CUSTOMER", "환불해 줘")), 55, true), validReq))
                .hasMessage("INVALID_SIMULATOR_INPUT");
        assertThat(controller.unreadable().getStatusCode().value()).isEqualTo(400);
    }
}
