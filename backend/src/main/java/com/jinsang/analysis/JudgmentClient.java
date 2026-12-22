package com.jinsang.analysis;

import java.util.List;

/** 외부 분석 입력은 검토 완료 대본에 한정한다. 회원 식별자, 음성, 저장 경로는 포함하지 않는다. */
public interface JudgmentClient {
    record Line(long id, String role, String text, String origin, boolean overlapsPrevious) {
        public Line(long id, String role, String text, String origin) {
            this(id, role, text, origin, false);
        }
    }
    record Conversation(int version, String userRole, String context, List<Line> turns, String ruleVersion) {
        public Conversation(int version, String userRole, String context, List<Line> turns) {
            this(version, userRole, context, turns, null);
        }
    }

    Judgment evaluate(Conversation conversation);
}
