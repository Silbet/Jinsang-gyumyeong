package com.jinsang.simulator;

import java.util.List;

interface SimulatorClient {
    boolean isAiConfigured();

    String engineMode();

    TurnOutput respondTurn(SimulatorCatalog.Scenario scenario, List<TurnMessage> history,
                           String userMessage, int currentTension, int nextTurnNumber, boolean customInput);

    EvaluationOutput evaluateSession(SimulatorCatalog.Scenario scenario, List<TurnMessage> fullHistory,
                                     int finalTension);

    record TurnMessage(String speaker, String text) {}

    record TurnOutput(String customerReply, String customerMood, int tensionDelta,
                      String turnCoaching, List<String> suggestedReplies, boolean resolved, String engine) {}

    record ImprovementItem(String original, String issue, String betterPhrase) {}

    record ScoreBreakdown(int boundary, int tone, int resolution) {}

    record EvaluationOutput(int score, String grade, String outcome, String summary,
                            List<String> goodExpressions, List<ImprovementItem> improvements,
                            String keyTakeaway, String engine, ScoreBreakdown breakdown) {}
}
