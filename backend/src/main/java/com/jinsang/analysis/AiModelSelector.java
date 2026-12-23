package com.jinsang.analysis;

import java.util.Locale;

/**
 * 대화형 보조 기능(후속 질문 챗봇·진상 대응 시뮬레이터)에 빠르고 가벼운 모델을 선택한다.
 * 명시적 환경 변수(JG_LIGHT_MODEL / JG_CHAT_MODEL)가 있으면 우선 사용하고,
 * 미설정 시 대형 판정 모델(JG_ANALYSIS_MODEL)을 동일 계열 경량 모델로 낮춘다.
 */
public final class AiModelSelector {
    private AiModelSelector() {}

    public static String resolveLightModel(String configuredLightModel, String analysisModel) {
        if (configuredLightModel != null && !configuredLightModel.isBlank()) {
            return configuredLightModel.trim();
        }
        if (analysisModel == null || analysisModel.isBlank()) {
            return "";
        }
        String base = analysisModel.trim();
        String lower = base.toLowerCase(Locale.ROOT);
        if (lower.contains("mini") || lower.contains("nano") || lower.contains("flash")
                || lower.contains("haiku") || lower.contains("small") || lower.contains("lite")) {
            return base;
        }
        if (lower.equals("gpt-5") || lower.startsWith("gpt-5-") || lower.startsWith("gpt-5.")) {
            return "gpt-5-mini";
        }
        if (lower.equals("gpt-4.1") || lower.startsWith("gpt-4.1-")) {
            return "gpt-4.1-mini";
        }
        if (lower.equals("gpt-4o") || lower.startsWith("gpt-4o-")) {
            return "gpt-4o-mini";
        }
        if (lower.equals("o3") || lower.equals("o1")) {
            return "o4-mini";
        }
        return base;
    }

    public static boolean isAutoDowngraded(String configuredLightModel, String analysisModel, String resolvedModel) {
        if (configuredLightModel != null && !configuredLightModel.isBlank()) {
            return false;
        }
        if (analysisModel == null || analysisModel.isBlank() || resolvedModel == null || resolvedModel.isBlank()) {
            return false;
        }
        return !analysisModel.trim().equals(resolvedModel.trim());
    }
}
