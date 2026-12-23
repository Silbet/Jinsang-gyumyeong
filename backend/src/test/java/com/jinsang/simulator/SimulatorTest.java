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
    void lists16ScenariosAcross8WorkplacesAnd3DifficultiesAlignedWithRulesV1() throws Exception {
        var res = controller.scenarios(validReq);
        assertThat(res.getHeaders().getCacheControl()).isEqualTo("no-store");
        var body = res.getBody();
        assertThat(body).isNotNull();
        assertThat(body.engine()).isEqualTo("RULE_GUIDE");
        assertThat(body.workplaces()).hasSize(8);
        assertThat(body.difficulties()).hasSize(3);
        assertThat(body.scenarios()).hasSize(16);
        assertThat(body.disclaimer()).contains("100% 가상");

        JsonNode rulesRoot;
        try (InputStream in = new ClassPathResource("judgment/rules-v1.json").getInputStream()) {
            rulesRoot = json.readTree(in);
        }
        Set<String> validRules = new HashSet<>();
        for (JsonNode rule : rulesRoot.path("rules")) {
            validRules.add(rule.path("id").asText());
        }
        var forbiddenInternalCode = java.util.regex.Pattern.compile(
                "rules-v1|\\b(P[1-6]|CO[12]|RV[12]|PR[12]|V[12]|G[1-3]|D[12]|A0[1-8]|B0[1-8]|C0[1-8]|D0[1-8]|SEVERE)\\b");
        Set<String> coveredWorkplaces = new HashSet<>();
        for (var sc : body.scenarios()) {
            coveredWorkplaces.add(sc.workplace());
            assertThat(sc.personaCode()).matches("^[A-D]0[1-8]$");
            assertThat(sc.personaName()).isNotBlank();
            assertThat(sc.ruleIds()).isNotEmpty();
            assertThat(validRules).containsAll(sc.ruleIds());
            assertThat(sc.initialSuggestions()).hasSize(3);
            for (String text : List.of(sc.title(), sc.personaName(), sc.summary(), sc.openingLine(), sc.goal())) {
                assertThat(forbiddenInternalCode.matcher(text).find())
                        .as("Scenario %s exposes internal code in: %s", sc.code(), text)
                        .isFalse();
            }
        }
        assertThat(coveredWorkplaces).containsExactlyInAnyOrder(
                "CAFE", "CONVENIENCE", "RESTAURANT", "CALL_CENTER",
                "RETAIL", "HOSPITAL", "SALON", "HOTEL");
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

    @Test
    void separatesEasyNormalHardDifficultyAndProducesWideScoreSpread() {
        var easy = catalog.findByCode("SIM-CAFE-01").orElseThrow();
        var normal = catalog.findByCode("SIM-CONV-02").orElseThrow();
        var hard = catalog.findByCode("SIM-CAFE-02").orElseThrow();

        // 초기 긴장도: 입문 < 보통 < 도전
        assertThat(easy.initialTension()).isLessThan(normal.initialTension());
        assertThat(normal.initialTension()).isLessThan(hard.initialTension());

        // 동일 좋은 답변이라도 입문은 크게 누그러지고, 도전은 적게 내려가며, 나쁜 답변은 도전에서 훨씬 크게 격앙
        int easyCalm = SimulatorService.calibrateTensionDelta(easy, -20, "죄송한데 기준상 어렵고 대신 샷 추가해 드릴게요.");
        int normalCalm = SimulatorService.calibrateTensionDelta(normal, -20, "죄송한데 기준상 어렵고 대신 샷 추가해 드릴게요.");
        int hardCalm = SimulatorService.calibrateTensionDelta(hard, -20, "죄송한데 기준상 어렵고 대신 샷 추가해 드릴게요.");
        assertThat(easyCalm).isLessThan(normalCalm);
        assertThat(normalCalm).isLessThan(hardCalm);

        int easyEsc = SimulatorService.calibrateTensionDelta(easy, 20, "말귀 못 알아들으세요? 나가세요!");
        int hardEsc = SimulatorService.calibrateTensionDelta(hard, 20, "말귀 못 알아들으세요? 나가세요!");
        assertThat(hardEsc).isGreaterThan(easyEsc + 10);

        // 점수 편차 검증: 감정 맞대응(D) << 규정 굴복/단답(C) << 보통/기준만(B) << 탄탄/완벽(A/S)
        var rudeEval = controller.evaluate(new SimulatorService.EvaluateRequest(
                "SIM-CAFE-02",
                List.of(
                        new SimulatorService.TurnInput("CUSTOMER", hard.openingLine()),
                        new SimulatorService.TurnInput("EMPLOYEE", "말귀 못 알아들으세요? 진상 부리지 말고 그냥 나가세요!")),
                98,
                true), validReq).getBody();
        assertThat(rudeEval).isNotNull();
        assertThat(rudeEval.score()).isLessThanOrEqualTo(35);
        assertThat(rudeEval.grade()).isEqualTo("D");
        assertThat(rudeEval.breakdown()).isNotNull();
        assertThat(rudeEval.breakdown().boundary() + rudeEval.breakdown().tone() + rudeEval.breakdown().resolution())
                .isEqualTo(rudeEval.score());

        var lazyEval = controller.evaluate(new SimulatorService.EvaluateRequest(
                "SIM-CAFE-02",
                List.of(
                        new SimulatorService.TurnInput("CUSTOMER", hard.openingLine()),
                        new SimulatorService.TurnInput("EMPLOYEE", "안 돼요"),
                        new SimulatorService.TurnInput("CUSTOMER", "뭐라고요?"),
                        new SimulatorService.TurnInput("EMPLOYEE", "싫어요")),
                95,
                true), validReq).getBody();
        assertThat(lazyEval).isNotNull();
        assertThat(lazyEval.score()).isLessThanOrEqualTo(40);
        assertThat(lazyEval.grade()).isIn("C", "D");

        var masterHardEval = controller.evaluate(new SimulatorService.EvaluateRequest(
                "SIM-CALL-02",
                List.of(
                        new SimulatorService.TurnInput("CUSTOMER", catalog.findByCode("SIM-CALL-02").orElseThrow().openingLine()),
                        new SimulatorService.TurnInput("EMPLOYEE", "고객님, 어제 전액 환불이 이미 완료돼 기준상 추가 보상은 불가해요. 해고 위협은 삼가 주세요."),
                        new SimulatorService.TurnInput("CUSTOMER", "정말 본사에 전화한다?"),
                        new SimulatorService.TurnInput("EMPLOYEE", "죄송하지만 위협 발언이 계속되면 보호 기준에 따라 통화를 종료하고 기록 보존 후 관리자께 인계하겠습니다.")),
                14,
                true), validReq).getBody();
        assertThat(masterHardEval).isNotNull();
        assertThat(masterHardEval.score()).isGreaterThanOrEqualTo(90);
        assertThat(masterHardEval.grade()).isEqualTo("S");
        assertThat(masterHardEval.score() - rudeEval.score()).isGreaterThanOrEqualTo(55);

        // AI가 관성적으로 84점을 주더라도 감정 맞대응 대화는 서버 보정으로 대폭 하향됨
        var lazyAi = new SimulatorClient.EvaluationOutput(
                84, "A", "HELD_BOUNDARY", "요약", List.of("잘한점"),
                List.of(new SimulatorClient.ImprovementItem("원문", "이유", "대안")),
                "원칙", "AI_LIGHT", new SimulatorClient.ScoreBreakdown(34, 25, 25));
        var calibratedRude = OpenAiSimulatorClient.calibrateAiEvaluation(
                hard,
                List.of(
                        new SimulatorClient.TurnMessage("CUSTOMER", hard.openingLine()),
                        new SimulatorClient.TurnMessage("EMPLOYEE", "어쩌라고요, 그냥 나가세요!")),
                92,
                lazyAi);
        assertThat(calibratedRude.score()).isLessThanOrEqualTo(35);
        assertThat(calibratedRude.grade()).isEqualTo("D");
    }

    @Test
    void mixesGoodTrapAndBadChoicesAcrossAll16ScenariosWithVariedPositions() {
        Set<Integer> goodIndices = new HashSet<>();
        for (var sc : catalog.all()) {
            for (var choices : List.of(sc.initialSuggestions(), sc.followUpSuggestions())) {
                int goodIdx = -1;
                boolean hasBad = false;
                boolean hasCaving = false;
                for (int i = 0; i < choices.size(); i++) {
                    String compact = choices.get(i).replaceAll("\\s+", "");
                    boolean esc = OpenAiSimulatorClient.isEscalationPhrase(compact);
                    boolean cave = OpenAiSimulatorClient.isCavingPhrase(compact);
                    if (esc) {
                        hasBad = true;
                        var badTurn = OpenAiSimulatorClient.ruleTurn(sc, choices.get(i), sc.initialTension(), 1);
                        assertThat(badTurn.customerMood()).as("bad choice in %s", sc.code()).isEqualTo("ESCALATED");
                        assertThat(badTurn.tensionDelta()).as("bad delta in %s", sc.code()).isPositive();
                    } else if (cave) {
                        hasCaving = true;
                    } else {
                        goodIdx = i;
                        var goodTurn = OpenAiSimulatorClient.ruleTurn(sc, choices.get(i), sc.initialTension(), 1);
                        assertThat(goodTurn.tensionDelta()).as("good delta in %s", sc.code()).isNegative();
                    }
                }
                assertThat(goodIdx).as("scenario %s must have a good choice", sc.code()).isNotNegative();
                assertThat(hasBad).as("scenario %s must include an escalation bad choice", sc.code()).isTrue();
                assertThat(hasCaving).as("scenario %s must include a caving trap choice", sc.code()).isTrue();
                if (choices == sc.initialSuggestions()) {
                    goodIndices.add(goodIdx);
                }
            }
            String recommended = OpenAiSimulatorClient.bestSuggestion(sc.initialSuggestions(), sc.followUpSuggestions());
            String recCompact = recommended.replaceAll("\\s+", "");
            assertThat(OpenAiSimulatorClient.isEscalationPhrase(recCompact)).isFalse();
            assertThat(OpenAiSimulatorClient.isCavingPhrase(recCompact)).isFalse();
        }
        assertThat(goodIndices).containsExactlyInAnyOrder(0, 1, 2);
    }

    @Test
    void enforcesMultiTurnGameplayUnlessDirectCustomReplyIsTrulyPerfect() {
        var easy = catalog.findByCode("SIM-CAFE-01").orElseThrow();
        var hardSafety = catalog.findByCode("SIM-CALL-02").orElseThrow();

        // 선택지 클릭(customInput=false)은 입문에서도 1턴 만에 절대 끝나지 않음
        String goodChoice = OpenAiSimulatorClient.bestSuggestion(easy.initialSuggestions(), easy.followUpSuggestions());
        var quickTurn1 = controller.turn(new SimulatorService.TurnRequest(
                "SIM-CAFE-01",
                List.of(new SimulatorService.TurnInput("CUSTOMER", easy.openingLine())),
                goodChoice,
                easy.initialTension(),
                true,
                false), validReq).getBody();
        assertThat(quickTurn1).isNotNull();
        assertThat(quickTurn1.finished()).isFalse();
        assertThat(quickTurn1.oneTurnClear()).isFalse();
        assertThat(quickTurn1.nextTension()).isGreaterThan(SimulatorService.resolveThreshold("EASY"));

        // 평범하고 짧은 직접 답변(customInput=true)도 1턴에 끝나지 않고 다음 턴으로 이어짐
        var ordinaryCustomTurn1 = controller.turn(new SimulatorService.TurnRequest(
                "SIM-CAFE-01",
                List.of(new SimulatorService.TurnInput("CUSTOMER", easy.openingLine())),
                "죄송한데 기준상 환불은 안 돼요.",
                easy.initialTension(),
                true,
                true), validReq).getBody();
        assertThat(ordinaryCustomTurn1).isNotNull();
        assertThat(ordinaryCustomTurn1.finished()).isFalse();
        assertThat(ordinaryCustomTurn1.oneTurnClear()).isFalse();

        // 직접 작성한 완벽한 답변(공감 + 명확한 기준 + 구체 대안 + 충분한 완성도)은 1턴 종결 허용
        var perfectCustomTurn1 = controller.turn(new SimulatorService.TurnRequest(
                "SIM-CAFE-01",
                List.of(new SimulatorService.TurnInput("CUSTOMER", easy.openingLine())),
                "손님, 입맛에 안 맞으셔서 정말 죄송해요. 다만 절반 이상 드신 음료는 매장 공통 기준상 환불이 불가해 대신 지금 바로 에스프레소 샷 추가나 농도 조절로 맞춰드릴까요?",
                easy.initialTension(),
                true,
                true), validReq).getBody();
        assertThat(perfectCustomTurn1).isNotNull();
        assertThat(perfectCustomTurn1.finished()).isTrue();
        assertThat(perfectCustomTurn1.oneTurnClear()).isTrue();
        assertThat(perfectCustomTurn1.customerMood()).isEqualTo("RESOLVED");

        // 고난도 안전 시나리오는 안전 보호·종료·인계까지 모두 갖춘 완벽한 직접 답변일 때만 1턴 종결
        var hardWithoutSafety = controller.turn(new SimulatorService.TurnRequest(
                "SIM-CALL-02",
                List.of(new SimulatorService.TurnInput("CUSTOMER", hardSafety.openingLine())),
                "고객님 불편하셨던 점은 죄송하지만 어제 환불이 이미 완료돼 매장 기준상 추가 현금 보상은 불가하며 대신 공식 고객센터 안내만 도와드릴 수 있어요.",
                hardSafety.initialTension(),
                true,
                true), validReq).getBody();
        assertThat(hardWithoutSafety).isNotNull();
        assertThat(hardWithoutSafety.finished()).isFalse();
        assertThat(hardWithoutSafety.oneTurnClear()).isFalse();

        var hardPerfect = controller.turn(new SimulatorService.TurnRequest(
                "SIM-CALL-02",
                List.of(new SimulatorService.TurnInput("CUSTOMER", hardSafety.openingLine())),
                "고객님, 불편하셨던 점은 안타깝지만 어제 전액 환불이 이미 완료돼 기준상 추가 현금 보상은 불가합니다. 해고 보복 위협을 계속하시면 보호 기준에 따라 통화 기록을 보존하고 여기서 상담을 종료한 뒤 관리자께 인계하겠습니다.",
                hardSafety.initialTension(),
                true,
                true), validReq).getBody();
        assertThat(hardPerfect).isNotNull();
        assertThat(hardPerfect.finished()).isTrue();
        assertThat(hardPerfect.oneTurnClear()).isTrue();

        // 도전 6턴 완주(오프닝 1 + 직원 6 + 손님 6 = 총 13개 메시지) 후 평가 API가 정상 동작해야 함
        var hardNonSafety = catalog.findByCode("SIM-CAFE-02").orElseThrow();
        var fullHistory = new java.util.ArrayList<SimulatorService.TurnInput>();
        fullHistory.add(new SimulatorService.TurnInput("CUSTOMER", hardNonSafety.openingLine()));
        int runningTension = hardNonSafety.initialTension();
        SimulatorService.TurnResponse lastTurn = null;
        for (int t = 1; t <= hardNonSafety.maxTurns(); t++) {
            String msg = "손님, 영업 마감 시간이라 포스 종료 기준상 더 머무르시기 어려워요.";
            lastTurn = controller.turn(new SimulatorService.TurnRequest(
                    hardNonSafety.code(),
                    List.copyOf(fullHistory),
                    msg,
                    runningTension,
                    true,
                    false), validReq).getBody();
            assertThat(lastTurn).isNotNull();
            fullHistory.add(new SimulatorService.TurnInput("EMPLOYEE", msg));
            fullHistory.add(new SimulatorService.TurnInput("CUSTOMER", lastTurn.customerReply()));
            runningTension = lastTurn.nextTension();
            if (lastTurn.finished()) {
                break;
            }
        }
        assertThat(lastTurn).isNotNull();
        assertThat(lastTurn.finished()).isTrue();
        assertThat(fullHistory.size()).isEqualTo(1 + hardNonSafety.maxTurns() * 2);
        var fullEval = controller.evaluate(new SimulatorService.EvaluateRequest(
                hardNonSafety.code(),
                List.copyOf(fullHistory),
                runningTension,
                true), validReq).getBody();
        assertThat(fullEval).isNotNull();
        assertThat(fullEval.score()).isBetween(5, 99);
    }
}
