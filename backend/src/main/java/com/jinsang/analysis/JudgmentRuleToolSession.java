package com.jinsang.analysis;

import com.jinsang.analysis.rule.JudgmentRule;
import com.jinsang.analysis.rule.JudgmentRuleSet;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 단일 분석 시도마다 새로 생성되는 Spring AI Tool Calling 실행기 겸 호출 기록기 (D-4).
 * 모델 응답의 주장이 아니라 서버가 직접 실행한 도구 호출 결과만 신뢰한다.
 */
public class JudgmentRuleToolSession {
    public static final String TOOL_NAME = "getJudgmentRules";

    private final JudgmentRuleSet ruleSet;
    private final AtomicInteger invocationCount = new AtomicInteger();
    private volatile boolean invalidCall;
    private volatile Map<String, JudgmentRule> returnedRulesById = Map.of();

    public JudgmentRuleToolSession(JudgmentRuleSet ruleSet) {
        this.ruleSet = Objects.requireNonNull(ruleSet, "ruleSet");
    }

    @Tool(
            name = TOOL_NAME,
            description = "서버에 고정된 규칙 버전에서 후보 행동 유형 ID 목록에 해당하는 진상 판단 기준과 일반 응대 기준을 조회한다. "
                    + "후보 유형은 중복 없는 허용 typeId 배열로 전달하고, 후보가 없으면 빈 배열 []을 전달한다."
    )
    public ToolRuleResponse getJudgmentRules(
            @ToolParam(description = "후보 행동 유형 ID 배열(예: [\"VERBAL_ABUSE\", \"PHYSICAL\"]). 후보가 없으면 빈 배열 []")
            List<String> typeIds) {
        int count = invocationCount.incrementAndGet();
        if (count > 1) {
            invalidCall = true;
            return new ToolRuleResponse(ruleSet.ruleVersion(), List.of());
        }
        try {
            List<JudgmentRule.PublicRule> publicRules = ruleSet.lookup(typeIds);
            Map<String, JudgmentRule> index = new LinkedHashMap<>();
            for (JudgmentRule.PublicRule publicRule : publicRules) {
                ruleSet.findRule(publicRule.id()).ifPresent(rule -> index.put(rule.id(), rule));
            }
            this.returnedRulesById = Collections.unmodifiableMap(index);
            return new ToolRuleResponse(ruleSet.ruleVersion(), publicRules);
        } catch (IllegalArgumentException ex) {
            invalidCall = true;
            return new ToolRuleResponse(ruleSet.ruleVersion(), List.of());
        }
    }

    public int invocationCount() {
        return invocationCount.get();
    }

    public boolean hasInvalidCall() {
        return invalidCall;
    }

    public boolean hasValidSingleCall() {
        return invocationCount.get() == 1 && !invalidCall;
    }

    public Optional<JudgmentRule> returnedRule(String ruleId) {
        if (ruleId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(returnedRulesById.get(ruleId));
    }

    public record ToolRuleResponse(String ruleVersion, List<JudgmentRule.PublicRule> rules) {}
}
