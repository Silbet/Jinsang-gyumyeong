package com.jinsang.analysis.rule;

import java.util.Optional;

/**
 * 버전별 진상 판단 기준 조회 저장소 인터페이스 (D-004).
 * 현재 구현체는 JSON 리소스를 서버 시작 시 검증해 메모리에 올리며, 향후 DB 이관 시 동일 계약을 유지한다.
 */
public interface JudgmentRuleRepository {
    String currentVersion();

    Optional<JudgmentRuleSet> findByVersion(String ruleVersion);

    default JudgmentRuleSet getRequiredVersion(String ruleVersion) {
        return findByVersion(ruleVersion)
                .orElseThrow(() -> new IllegalArgumentException("Unknown judgment rule version: " + ruleVersion));
    }
}
