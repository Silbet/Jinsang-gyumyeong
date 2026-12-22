package com.jinsang.analysis.rule;

import com.jinsang.analysis.Judgment;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 시작 시 검증을 마친 단일 버전의 판단 기준 묶음.
 */
public final class JudgmentRuleSet {
    // analysis_result.prompt_version VARCHAR(32)에서 "tool-"(5자) 접두사를 제외한 최대 길이
    public static final int MAX_RULE_VERSION_LENGTH = 27;

    private final String ruleVersion;
    private final Map<String, String> types;
    private final List<JudgmentRule> rules;
    private final Map<String, JudgmentRule> rulesById;

    public JudgmentRuleSet(String ruleVersion, Map<String, String> types, List<JudgmentRule> rules) {
        this.ruleVersion = requireText(ruleVersion, "ruleVersion");
        if (this.ruleVersion.length() > MAX_RULE_VERSION_LENGTH) {
            throw new IllegalArgumentException(
                    "ruleVersion must be at most " + MAX_RULE_VERSION_LENGTH + " characters: " + this.ruleVersion.length());
        }
        if (types == null || types.isEmpty()) {
            throw new IllegalArgumentException("Judgment rule types must not be empty");
        }
        Map<String, String> cleanTypes = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : types.entrySet()) {
            String key = requireText(entry.getKey(), "typeId");
            String label = requireText(entry.getValue(), "type label for " + key);
            cleanTypes.put(key, label);
        }
        this.types = Collections.unmodifiableMap(cleanTypes);

        if (rules == null || rules.isEmpty()) {
            throw new IllegalArgumentException("Judgment rules must not be empty");
        }
        Map<String, JudgmentRule> index = new LinkedHashMap<>();
        List<JudgmentRule> normalizedRules = new java.util.ArrayList<>(rules.size());
        Set<String> coveredTypes = new HashSet<>();
        boolean hasNoneGeneral = false;
        boolean hasMildGeneral = false;
        for (JudgmentRule rule : rules) {
            JudgmentRule normalized = validateAndNormalizeRule(rule, cleanTypes);
            if (index.put(normalized.id(), normalized) != null) {
                throw new IllegalArgumentException("Duplicate rule id in version " + this.ruleVersion + ": " + normalized.id());
            }
            if (normalized.typeId() != null) {
                coveredTypes.add(normalized.typeId());
            } else if (normalized.level() == Judgment.Level.NONE) {
                hasNoneGeneral = true;
            } else if (normalized.level() == Judgment.Level.MILD) {
                hasMildGeneral = true;
            }
            normalizedRules.add(normalized);
        }
        if (!hasNoneGeneral) {
            throw new IllegalArgumentException("General NONE rule is missing in version " + this.ruleVersion);
        }
        if (!hasMildGeneral) {
            throw new IllegalArgumentException("General MILD rule is missing in version " + this.ruleVersion);
        }
        if ("v1".equals(this.ruleVersion)) {
            requireGeneralRule(index, "G1", Judgment.Level.NONE);
            requireGeneralRule(index, "G2", Judgment.Level.MILD);
            requireGeneralRule(index, "G3", Judgment.Level.MILD);
        }
        for (String registeredType : cleanTypes.keySet()) {
            if (!coveredTypes.contains(registeredType)) {
                throw new IllegalArgumentException(
                        "Registered type has no rules in version " + this.ruleVersion + ": " + registeredType);
            }
        }
        this.rules = List.copyOf(normalizedRules);
        this.rulesById = Collections.unmodifiableMap(index);
    }

    private void requireGeneralRule(Map<String, JudgmentRule> index, String id, Judgment.Level expectedLevel) {
        JudgmentRule rule = index.get(id);
        if (rule == null || rule.typeId() != null || rule.level() != expectedLevel) {
            throw new IllegalArgumentException(
                    "Required general rule " + id + "(" + expectedLevel + ") is missing in version " + this.ruleVersion);
        }
    }

    private static JudgmentRule validateAndNormalizeRule(JudgmentRule rule, Map<String, String> registeredTypes) {
        if (rule == null) {
            throw new IllegalArgumentException("Rule entry must not be null");
        }
        String id = requireText(rule.id(), "rule.id");
        String when = requireText(rule.when(), "rule.when for " + id);
        String except = requireText(rule.except(), "rule.except for " + id);
        String example = requireText(rule.example(), "rule.example for " + id);
        if (rule.level() == null) {
            throw new IllegalArgumentException("rule.level must not be null for " + id);
        }
        boolean general = rule.level() == Judgment.Level.NONE || rule.level() == Judgment.Level.MILD;
        String typeId = rule.typeId();
        if (general) {
            if (typeId != null) {
                throw new IllegalArgumentException("General rule must have null typeId: " + id);
            }
        } else if (typeId == null || !registeredTypes.containsKey(typeId)) {
            throw new IllegalArgumentException("Unregistered or missing typeId for rule " + id);
        }
        if (rule.evidenceRefs() == null || rule.evidenceRefs().isEmpty()
                || rule.evidenceRefs().stream().anyMatch(ref -> ref == null || ref.isBlank())) {
            throw new IllegalArgumentException("Rule must declare non-empty evidenceRefs: " + id);
        }
        List<String> cleanRefs = rule.evidenceRefs().stream().map(String::trim).toList();
        return new JudgmentRule(id, typeId, rule.level(), when, except, example, cleanRefs);
    }

    public String ruleVersion() {
        return ruleVersion;
    }

    public Map<String, String> types() {
        return types;
    }

    public List<JudgmentRule> rules() {
        return rules;
    }

    public Optional<JudgmentRule> findRule(String ruleId) {
        if (ruleId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(rulesById.get(ruleId));
    }

    public String typeLabel(String typeId) {
        return typeId == null ? null : types.get(typeId);
    }

    /**
     * 모델이 요청한 후보 유형 ID 목록과 일반 기준(typeId == null)만 선별해 반환한다.
     * 중복되거나 등록되지 않은 유형 ID가 포함되면 예외를 던진다.
     */
    public List<JudgmentRule.PublicRule> lookup(List<String> typeIds) {
        if (typeIds == null) {
            throw new IllegalArgumentException("typeIds must not be null");
        }
        Set<String> requested = new HashSet<>();
        for (String typeId : typeIds) {
            if (typeId == null || !types.containsKey(typeId)) {
                throw new IllegalArgumentException("Unknown judgment typeId: " + typeId);
            }
            if (!requested.add(typeId)) {
                throw new IllegalArgumentException("Duplicate judgment typeId: " + typeId);
            }
        }
        return rules.stream()
                .filter(rule -> rule.typeId() == null || requested.contains(rule.typeId()))
                .map(JudgmentRule::toPublicRule)
                .toList();
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Required rule field is blank: " + field);
        }
        return value.trim();
    }
}
