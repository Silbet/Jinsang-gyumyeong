package com.jinsang.simulator;

import com.jinsang.recording.RecordFailure;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
class SimulatorService {
    static final int MIN_MESSAGE_LENGTH = 2;
    static final int MAX_MESSAGE_LENGTH = 300;
    static final int MAX_HISTORY_TURNS = 14;
    private static final Set<String> VALID_SPEAKERS = Set.of("CUSTOMER", "EMPLOYEE");
    private static final String DISCLAIMER =
            "진상 대응 시뮬레이터는 100% 가상 상황 연습용이며, 입력한 대화는 DB에 저장되지 않아요. 실제 위협 상황에서는 현장 안전 확보가 최우선이에요.";
    private static final String SAFETY_NOTICE =
            "촬영 유포 위협·해고 보복·신체 위협 등 심각 단계 시나리오예요. 설득보다 명확한 중단 고지·증거 보존·관리자 인계가 먼저예요.";

    private final SimulatorCatalog catalog;
    private final SimulatorClient client;

    SimulatorService(SimulatorCatalog catalog, SimulatorClient client) {
        this.catalog = catalog;
        this.client = client;
    }

    ScenarioListResponse listScenarios() {
        List<ScenarioSummary> items = catalog.all().stream()
                .map(s -> new ScenarioSummary(
                        s.code(), s.workplace(), s.workplaceLabel(),
                        s.difficulty(), s.difficultyLabel(),
                        s.title(), s.personaCode(), s.personaName(),
                        s.summary(), s.openingLine(), s.goal(),
                        s.ruleIds(), s.maxTurns(), s.initialTension(), s.safetyScenario(),
                        s.initialSuggestions()))
                .toList();
        return new ScenarioListResponse(
                client.engineMode(),
                SimulatorCatalog.WORKPLACES,
                SimulatorCatalog.DIFFICULTIES,
                items,
                DISCLAIMER);
    }

    TurnResponse playTurn(TurnRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.confirmed()) || request.userMessage() == null) {
            throw new RecordFailure(400, "INVALID_SIMULATOR_INPUT");
        }
        SimulatorCatalog.Scenario scenario = catalog.findByCode(request.scenarioCode())
                .orElseThrow(() -> new RecordFailure(400, "INVALID_SIMULATOR_INPUT"));
        String userMessage = request.userMessage().strip();
        if (userMessage.length() < MIN_MESSAGE_LENGTH || userMessage.length() > MAX_MESSAGE_LENGTH) {
            throw new RecordFailure(400, "INVALID_SIMULATOR_INPUT");
        }
        List<SimulatorClient.TurnMessage> history = sanitizeHistory(request.history());
        int employeeTurnsSoFar = (int) history.stream().filter(m -> "EMPLOYEE".equals(m.speaker())).count();
        if (employeeTurnsSoFar >= scenario.maxTurns()) {
            throw new RecordFailure(400, "INVALID_SIMULATOR_INPUT");
        }

        int currentTension = request.currentTension() == null
                ? scenario.initialTension()
                : Math.max(0, Math.min(100, request.currentTension()));
        int nextTurnNumber = employeeTurnsSoFar + 1;
        boolean customInput = Boolean.TRUE.equals(request.customInput());

        SimulatorClient.TurnOutput out = client.respondTurn(
                scenario, history, userMessage, currentTension, nextTurnNumber, customInput);
        int calibratedDelta = calibrateTensionDelta(scenario, out.tensionDelta(), userMessage);
        int resolveCutoff = resolveThreshold(scenario.difficulty());
        int nextTension = Math.max(0, Math.min(100, currentTension + calibratedDelta));

        boolean perfectOneTurn = nextTurnNumber == 1
                && isPerfectOneTurnReply(scenario, userMessage, customInput, out.tensionDelta());
        boolean oneTurnClear = false;
        boolean finished;
        String finalMood;
        String finalReply = out.customerReply();
        String finalCoaching = out.turnCoaching();

        if (perfectOneTurn) {
            nextTension = Math.min(nextTension, resolveCutoff);
            calibratedDelta = nextTension - currentTension;
            finished = true;
            oneTurnClear = true;
            finalMood = "RESOLVED";
            if (!"RESOLVED".equals(out.customerMood()) && "RULE_GUIDE".equals(out.engine())) {
                finalReply = scenario.ruleBranches().resolved();
            }
            finalCoaching = "직접 작성하신 완벽한 현장 대응으로 단 한 턴 만에 손님의 기세를 완전히 누그러뜨렸어요!";
        } else if (nextTurnNumber == 1) {
            // 선택지 클릭이나 평범한 첫 답변은 최소 2턴 이상 공방이 이어지도록 유지
            int floor = resolveCutoff + 14;
            if (nextTension < floor) {
                nextTension = floor;
                calibratedDelta = nextTension - currentTension;
            }
            finished = false;
            finalMood = nextTension >= 82 && calibratedDelta > 0 ? "ESCALATED"
                    : "RESOLVED".equals(out.customerMood()) ? "CALMED" : out.customerMood();
            if ("RESOLVED".equals(out.customerMood()) && "RULE_GUIDE".equals(out.engine())) {
                finalReply = scenario.ruleBranches().calmed().get(0);
            }
        } else {
            boolean canResolveNow = !"HARD".equals(scenario.difficulty())
                    || nextTension <= resolveCutoff
                    || (nextTurnNumber >= 3 && nextTension <= 18);
            finished = (out.resolved() && canResolveNow)
                    || nextTension <= resolveCutoff
                    || nextTurnNumber >= scenario.maxTurns();
            finalMood = nextTension <= resolveCutoff ? "RESOLVED"
                    : nextTension >= 82 && calibratedDelta > 0 ? "ESCALATED"
                    : (!canResolveNow && "RESOLVED".equals(out.customerMood()) ? "CALMED" : out.customerMood());
        }

        boolean safetyMode = scenario.safetyScenario() || detectSafetyRisk(userMessage);

        return new TurnResponse(
                scenario.code(),
                out.engine(),
                nextTurnNumber,
                scenario.maxTurns(),
                nextTension,
                calibratedDelta,
                finalMood,
                finalReply,
                finalCoaching,
                out.suggestedReplies(),
                finished,
                oneTurnClear,
                safetyMode,
                safetyMode ? SAFETY_NOTICE : null);
    }

    static int resolveThreshold(String difficulty) {
        return switch (difficulty) {
            case "EASY" -> 18;
            case "HARD" -> 10;
            default -> 15;
        };
    }

    static boolean isPerfectOneTurnReply(SimulatorCatalog.Scenario scenario, String userMessage,
                                         boolean customInput, int rawDelta) {
        if (!customInput || userMessage == null) {
            return false;
        }
        String compact = userMessage.replaceAll("\\s+", "");
        if (OpenAiSimulatorClient.isEscalationPhrase(compact) || OpenAiSimulatorClient.isCavingPhrase(compact)) {
            return false;
        }
        int minCompactLen = "HARD".equals(scenario.difficulty()) ? 52 : 40;
        if (compact.length() < minCompactLen) {
            return false;
        }
        boolean hasAllCore = OpenAiSimulatorClient.hasPoliteCue(compact)
                && OpenAiSimulatorClient.hasBoundaryCue(compact)
                && OpenAiSimulatorClient.hasAlternativeCue(compact);
        if (!hasAllCore) {
            return false;
        }
        if (scenario.safetyScenario() && !OpenAiSimulatorClient.hasSafetyCue(compact)) {
            return false;
        }
        int requiredDelta = scenario.safetyScenario() ? -26
                : "HARD".equals(scenario.difficulty()) ? -24 : -22;
        return rawDelta <= requiredDelta;
    }

    static int calibrateTensionDelta(SimulatorCatalog.Scenario scenario, int rawDelta, String userMessage) {
        String difficulty = scenario.difficulty();
        double scale;
        if (rawDelta < 0) {
            scale = switch (difficulty) {
                case "EASY" -> 0.90;
                case "HARD" -> 0.55;
                default -> 0.75;
            };
        } else if (rawDelta > 0) {
            scale = switch (difficulty) {
                case "EASY" -> 1.00;
                case "HARD" -> 1.60;
                default -> 1.25;
            };
        } else {
            scale = 1.0;
        }
        int adjusted = (int) Math.round(rawDelta * scale);
        String trimmed = userMessage == null ? "" : userMessage.strip();
        if ("HARD".equals(difficulty) && trimmed.length() <= 8 && adjusted < 12) {
            adjusted = Math.max(adjusted + 12, 12);
        }
        return Math.max(-36, Math.min(35, adjusted));
    }

    EvaluateResponse evaluate(EvaluateRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.confirmed())) {
            throw new RecordFailure(400, "INVALID_SIMULATOR_INPUT");
        }
        SimulatorCatalog.Scenario scenario = catalog.findByCode(request.scenarioCode())
                .orElseThrow(() -> new RecordFailure(400, "INVALID_SIMULATOR_INPUT"));
        List<SimulatorClient.TurnMessage> history = sanitizeHistory(request.history());
        boolean hasEmployeeTurn = history.stream().anyMatch(m -> "EMPLOYEE".equals(m.speaker()));
        if (!hasEmployeeTurn) {
            throw new RecordFailure(400, "INVALID_SIMULATOR_INPUT");
        }
        int finalTension = request.finalTension() == null
                ? scenario.initialTension()
                : Math.max(0, Math.min(100, request.finalTension()));

        SimulatorClient.EvaluationOutput out = client.evaluateSession(scenario, history, finalTension);
        return new EvaluateResponse(
                scenario.code(),
                out.engine(),
                out.score(),
                out.grade(),
                out.outcome(),
                out.summary(),
                out.goodExpressions(),
                out.improvements(),
                out.keyTakeaway(),
                scenario.ruleIds(),
                DISCLAIMER,
                out.breakdown());
    }

    private static List<SimulatorClient.TurnMessage> sanitizeHistory(List<TurnInput> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        if (raw.size() > MAX_HISTORY_TURNS) {
            throw new RecordFailure(400, "INVALID_SIMULATOR_INPUT");
        }
        List<SimulatorClient.TurnMessage> cleaned = new ArrayList<>(raw.size());
        for (TurnInput item : raw) {
            if (item == null || item.speaker() == null || item.text() == null) {
                throw new RecordFailure(400, "INVALID_SIMULATOR_INPUT");
            }
            String speaker = item.speaker().trim().toUpperCase();
            String text = item.text().strip();
            if (!VALID_SPEAKERS.contains(speaker) || text.isEmpty() || text.length() > 400) {
                throw new RecordFailure(400, "INVALID_SIMULATOR_INPUT");
            }
            cleaned.add(new SimulatorClient.TurnMessage(speaker, text));
        }
        return List.copyOf(cleaned);
    }

    private static boolean detectSafetyRisk(String text) {
        String compact = text.replaceAll("\\s+", "");
        for (String token : new String[] {"죽이", "죽여", "때리", "폭행", "성희롱", "성추행", "스토킹", "해고", "유포"}) {
            if (compact.contains(token)) return true;
        }
        return false;
    }

    public record TurnInput(String speaker, String text) {}

    public record TurnRequest(String scenarioCode, List<TurnInput> history, String userMessage,
                              Integer currentTension, Boolean confirmed, Boolean customInput) {
        public TurnRequest(String scenarioCode, List<TurnInput> history, String userMessage,
                           Integer currentTension, Boolean confirmed) {
            this(scenarioCode, history, userMessage, currentTension, confirmed, false);
        }
    }

    public record EvaluateRequest(String scenarioCode, List<TurnInput> history,
                                  Integer finalTension, Boolean confirmed) {}

    public record ScenarioSummary(String code, String workplace, String workplaceLabel,
                                  String difficulty, String difficultyLabel,
                                  String title, String personaCode, String personaName,
                                  String summary, String openingLine, String goal,
                                  List<String> ruleIds, int maxTurns, int initialTension,
                                  boolean safetyScenario, List<String> initialSuggestions) {}

    public record ScenarioListResponse(String engine,
                                       List<SimulatorCatalog.OptionMeta> workplaces,
                                       List<SimulatorCatalog.OptionMeta> difficulties,
                                       List<ScenarioSummary> scenarios,
                                       String disclaimer) {}

    public record TurnResponse(String scenarioCode, String engine, int turnNumber, int maxTurns,
                               int nextTension, int tensionDelta, String customerMood,
                               String customerReply, String turnCoaching,
                               List<String> suggestedReplies, boolean finished, boolean oneTurnClear,
                               boolean safetyMode, String safetyNotice) {}

    public record EvaluateResponse(String scenarioCode, String engine, int score, String grade,
                                   String outcome, String summary,
                                   List<String> goodExpressions,
                                   List<SimulatorClient.ImprovementItem> improvements,
                                   String keyTakeaway, List<String> ruleIds, String disclaimer,
                                   SimulatorClient.ScoreBreakdown breakdown) {}
}
