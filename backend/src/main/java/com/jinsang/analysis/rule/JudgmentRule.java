package com.jinsang.analysis.rule;

import com.jinsang.analysis.Judgment;
import java.util.List;

/**
 * 버전별 판단 기준 파일의 단일 규칙 정의.
 * evidenceRefs는 내부 조사 근거 참조용이며 모델 도구 응답에는 전달하지 않는다.
 */
public record JudgmentRule(
        String id,
        String typeId,
        Judgment.Level level,
        String when,
        String except,
        String example,
        List<String> evidenceRefs
) {
    public PublicRule toPublicRule() {
        return new PublicRule(id, typeId, level.name(), when, except, example);
    }

    public record PublicRule(
            String id,
            String typeId,
            String level,
            String when,
            String except,
            String example
    ) {}
}
