package com.jinsang.analysis;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.jinsang.recording.RecordFailure;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public record Judgment(String status, List<Finding> findings, String summary, String empathy,
                       String advice, String example, String reason, List<String> questions,
                       String ruleVersion, String situationTitle) {
    static final int MAX_SITUATION_TITLE_LENGTH = 60;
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
        this(status, findings, summary, empathy, advice, example, reason, questions, null, null);
    }

    public Judgment(String status, List<Finding> findings, String summary, String empathy,
                    String advice, String example, String reason, List<String> questions,
                    String ruleVersion) {
        this(status, findings, summary, empathy, advice, example, reason, questions, ruleVersion, null);
    }

    public static String sanitizeSituationTitle(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String clean = raw.replaceAll("\\s+", " ").strip();
        if (clean.length() >= 2) {
            char first = clean.charAt(0);
            char last = clean.charAt(clean.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')
                    || (first == '“' && last == '”')) {
                clean = clean.substring(1, clean.length() - 1).strip();
            }
        }
        while (clean.endsWith(".") || clean.endsWith("。")) {
            clean = clean.substring(0, clean.length() - 1).strip();
        }
        if (clean.length() < 3) {
            return null;
        }
        if (clean.length() > MAX_SITUATION_TITLE_LENGTH) {
            clean = clean.substring(0, MAX_SITUATION_TITLE_LENGTH - 1).stripTrailing() + "…";
        }
        return clean;
    }

    public enum Level { NONE, MILD, CAUTION, SEVERE }

    public record PrimaryEvidence(long turnId, String quote) {
        public PrimaryEvidence {
            quote = (quote == null || quote.isBlank()) ? null : quote.trim();
        }
    }

    public record Finding(String role, Level level, String type, List<Long> evidenceIds, String reason,
                          String impact, String alternative, String ruleId,
                          @JsonDeserialize(using = OptionalCode.class) String nicknameCode,
                          List<PrimaryEvidence> primaryEvidence,
                          List<Long> contextEvidenceIds) {
        public Finding(String role, Level level, String type, List<Long> evidenceIds, String reason,
                       String impact, String alternative) {
            this(role, level, type, evidenceIds, reason, impact, alternative, null, null, List.of(), List.of());
        }

        public Finding(String role, Level level, String type, List<Long> evidenceIds, String reason,
                       String impact, String alternative, String ruleId, String nicknameCode) {
            this(role, level, type, evidenceIds, reason, impact, alternative, ruleId, nicknameCode,
                    List.of(), List.of());
        }

        public Finding {
            String normalized = normalizeNicknameCode(nicknameCode);
            if (level != Level.CAUTION || normalized == null || !matchesNickname(type, normalized)) {
                nicknameCode = null;
            } else {
                nicknameCode = normalized;
            }
            primaryEvidence = primaryEvidence == null ? List.of() : List.copyOf(primaryEvidence);
            contextEvidenceIds = contextEvidenceIds == null ? List.of() : List.copyOf(contextEvidenceIds);
        }

        private static String normalizeNicknameCode(String raw) {
            if (raw == null) return null;
            String trimmed = raw.trim();
            if (trimmed.matches("v2:[A-D]0[1-8]")) return trimmed;
            if (trimmed.matches("[A-D]0[1-8]")) return "v2:" + trimmed;
            return null;
        }
    }

    // 기존 사전의 분류도 유지하고, 새 규칙으로 이동한 세 코드만 추가 허용한다.
    private static boolean matchesNickname(String type, String code) {
        if ("비신체적 강요·보복 압박".equals(type)) return code.equals("v2:A06") || code.equals("v2:A07");
        if ("사생활 침해".equals(type)) return code.equals("v2:D05");
        return List.of("보상·특혜 압박", "폭언·모욕", "반복 요구·운영 방해", "수칙 위반·타인 방해")
                .get(code.charAt(3) - 'A').equals(type);
    }

    // 선택 필드의 형식 오류는 유효한 판정과 근거를 무효화하지 않는다.
    public static final class OptionalCode extends JsonDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_STRING)) return parser.getText();
            parser.skipChildren();
            return null;
        }
    }

    // validate()로 양쪽 근거를 확인한 뒤 저장할 표시용 코드만 선별한다.
    List<Finding> displayFindings() {
        boolean safety = findings.stream().anyMatch(f -> f.level == Level.SEVERE
                || "성희롱·성적 접촉".equals(f.type)
                || "신체 위협·폭력".equals(f.type)
                || "신체 위협·폭력·기물 파손".equals(f.type));
        var seen = new HashSet<String>();
        var result = new ArrayList<Finding>();
        for (var f : findings) {
            if (f.nicknameCode != null && (safety || !seen.add(f.role))) {
                result.add(new Finding(f.role, f.level, f.type, f.evidenceIds, f.reason,
                        f.impact, f.alternative, f.ruleId, null, f.primaryEvidence, f.contextEvidenceIds));
            } else {
                result.add(f);
            }
        }
        return List.copyOf(result);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Response(String advice, String example, String situationTitle) {
        public Response(String advice, String example) {
            this(advice, example, null);
        }
    }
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
            validatePrimaryAndContext(finding, input, toolMode);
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

    private static void validatePrimaryAndContext(Finding finding, JudgmentClient.Conversation input,
                                                  boolean toolMode) {
        var evidenceSet = new HashSet<>(finding.evidenceIds);
        if (finding.primaryEvidence.size() > 2) {
            throw invalid();
        }
        var seenPrimary = new HashSet<Long>();
        for (PrimaryEvidence item : finding.primaryEvidence) {
            if (item == null || !evidenceSet.contains(item.turnId()) || !seenPrimary.add(item.turnId())) {
                throw invalid();
            }
            if (item.quote() != null) {
                var turn = input.turns().stream().filter(line -> line.id() == item.turnId()).findFirst()
                        .orElseThrow(Judgment::invalid);
                if (item.quote().length() > 300 || turn.text() == null || !turn.text().contains(item.quote())) {
                    throw invalid();
                }
            }
        }
        if (finding.contextEvidenceIds.size() > 6
                || new HashSet<>(finding.contextEvidenceIds).size() != finding.contextEvidenceIds.size()) {
            throw invalid();
        }
        for (Long contextId : finding.contextEvidenceIds) {
            if (contextId == null || evidenceSet.contains(contextId)
                    || input.turns().stream().noneMatch(line -> line.id() == contextId
                            && (!toolMode || "STT".equals(line.origin()) || "CORRECTED".equals(line.origin())))) {
                throw invalid();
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
