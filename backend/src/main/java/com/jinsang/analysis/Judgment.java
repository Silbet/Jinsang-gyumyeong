package com.jinsang.analysis;

import com.jinsang.recording.RecordFailure;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public record Judgment(String status, List<Finding> findings, String summary, String empathy,
                       String advice, String example, String reason, List<String> questions,
                       String ruleVersion) {
    static final List<String> TYPES = List.of(
            "보상·특혜 압박",
            "폭언·모욕",
            "성희롱·성적 접촉",
            "반복 요구·운영 방해",
            "수칙 위반·타인 방해",
            "신체 위협·폭력·기물 파손",
            "비신체적 강요·보복 압박",
            "사생활 침해",
            // 과거 review-v1/v2 호환 명칭
            "신체 위협·폭력");

    public Judgment(String status, List<Finding> findings, String summary, String empathy,
                    String advice, String example, String reason, List<String> questions) {
        this(status, findings, summary, empathy, advice, example, reason, questions, null);
    }

    public enum Level { NONE, MILD, CAUTION, SEVERE }

    public record Finding(String role, Level level, String type, List<Long> evidenceIds, String reason,
                          String impact, String alternative, String ruleId) {
        public Finding(String role, Level level, String type, List<Long> evidenceIds, String reason,
                       String impact, String alternative) {
            this(role, level, type, evidenceIds, reason, impact, alternative, null);
        }
    }

    public record Response(String advice, String example) {}
    public record Missing(String reason, List<String> questions) {}

    static RecordFailure invalid() {
        return new RecordFailure(502, "INVALID_ANALYSIS");
    }

    public boolean deferred() {
        return "NEEDS_INFO".equals(status);
    }

    void validate(JudgmentClient.Conversation input) {
        if (deferred()) {
            if (findings != null && !findings.isEmpty() || summary != null || empathy != null
                    || advice != null || example != null || !text(reason, 1000) || questions == null
                    || questions.isEmpty() || questions.size() > 4 || questions.stream().anyMatch(q -> !text(q, 500))) {
                throw invalid();
            }
            return;
        }
        if (!"READY".equals(status) || !text(summary, 500) || !text(empathy, 1000) || !text(advice, 2000)
                || !text(example, 1000) || reason != null || questions != null && !questions.isEmpty()
                || findings == null || findings.size() < 2 || findings.size() > 16) {
            throw invalid();
        }
        boolean toolMode = ruleVersion != null;
        var roles = new HashSet<String>();
        for (Finding finding : findings) {
            if (finding == null || finding.level == null || !text(finding.reason, 1000)
                    || !("EMPLOYEE".equals(finding.role) || "CUSTOMER".equals(finding.role))
                    || finding.evidenceIds == null || finding.evidenceIds.isEmpty() || finding.evidenceIds.size() > 12
                    || new HashSet<>(finding.evidenceIds).size() != finding.evidenceIds.size()) {
                throw invalid();
            }
            roles.add(finding.role);
            validateFindingDetails(finding, toolMode);
            for (Long id : finding.evidenceIds) {
                if (id == null || input.turns().stream().noneMatch(line -> line.id() == id
                        && line.role().equals(finding.role)
                        && (!toolMode || "STT".equals(line.origin()) || "CORRECTED".equals(line.origin())))) {
                    throw invalid();
                }
            }
        }
        if (!roles.equals(Set.of("EMPLOYEE", "CUSTOMER"))) {
            throw invalid();
        }
        if (!toolMode) {
            for (String role : roles) {
                var side = findings.stream().filter(f -> role.equals(f.role)).toList();
                if (side.stream().anyMatch(f -> f.level == Level.NONE)
                        && side.stream().anyMatch(f -> f.level != Level.NONE)) {
                    throw invalid();
                }
            }
        }
    }

    private static void validateFindingDetails(Finding finding, boolean toolMode) {
        if (toolMode && !text(finding.ruleId, 32)) {
            throw invalid();
        }
        if (finding.level == Level.NONE) {
            if (finding.type != null || finding.impact != null || finding.alternative != null) {
                throw invalid();
            }
            return;
        }
        if (finding.level == Level.MILD) {
            if (toolMode) {
                if (finding.type != null || !text(finding.impact, 1000) || !text(finding.alternative, 1000)) {
                    throw invalid();
                }
            } else if (finding.type == null || !TYPES.contains(finding.type)
                    || !text(finding.impact, 1000) || !text(finding.alternative, 1000)) {
                throw invalid();
            }
            return;
        }
        // CAUTION / SEVERE
        if (finding.type == null || !TYPES.contains(finding.type)) {
            throw invalid();
        }
        if (toolMode) {
            if ((finding.impact != null && !text(finding.impact, 1000))
                    || (finding.alternative != null && !text(finding.alternative, 1000))) {
                throw invalid();
            }
        } else if (!text(finding.impact, 1000) || !text(finding.alternative, 1000)) {
            throw invalid();
        }
    }

    private static boolean text(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max;
    }

    Level level(String role) {
        return findings.stream().filter(f -> f.role.equals(role)).map(Finding::level).max(Level::compareTo).orElseThrow();
    }

    static String verdict(Level employee, Level customer) {
        boolean staff = employee.compareTo(Level.CAUTION) >= 0;
        boolean guest = customer.compareTo(Level.CAUTION) >= 0;
        return staff ? (guest ? "BOTH" : "EMPLOYEE") : (guest ? "CUSTOMER" : "NEITHER");
    }
}
