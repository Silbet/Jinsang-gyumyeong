package com.jinsang.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jinsang.analysis.Judgment.Finding;
import com.jinsang.analysis.Judgment.Level;
import com.jinsang.analysis.JudgmentClient.Conversation;
import com.jinsang.analysis.JudgmentClient.Line;
import com.jinsang.recording.RecordFailure;
import com.jinsang.transcript.MaskMode;
import com.jinsang.transcript.ReviewStatus;
import com.jinsang.transcript.Speaker;
import com.jinsang.transcript.Utterance;
import com.jinsang.transcript.UtteranceOrigin;
import java.util.List;
import org.junit.jupiter.api.Test;

class JudgmentTest {
    private final Conversation input = new Conversation(1, "EMPLOYEE", null,
            List.of(new Line(11, "EMPLOYEE", "안내", "STT"), new Line(12, "CUSTOMER", "문의", "CORRECTED")));

    @Test
    void computesAllSixteenPairsWithoutAveraging() {
        for (var employee : Level.values()) {
            for (var customer : Level.values()) {
                boolean staff = employee == Level.CAUTION || employee == Level.SEVERE;
                boolean guest = customer == Level.CAUTION || customer == Level.SEVERE;
                String expected = staff && guest ? "BOTH" : staff ? "EMPLOYEE" : guest ? "CUSTOMER" : "NEITHER";
                assertThat(Judgment.verdict(employee, customer)).isEqualTo(expected);
            }
        }
    }

    @Test
    void rejectsOtherSpeakerUnknownTurnOrMissingAdvice() {
        var normal = new Finding("EMPLOYEE", Level.NONE, null, List.of(11L), "절차 안내", null, null);
        for (long invalid : List.of(11L, 999L)) {
            var wrong = new Finding("CUSTOMER", Level.MILD, "폭언·모욕", List.of(invalid), "가상", "가상", "가상");
            assertThatThrownBy(() -> ready(normal, wrong).validate(input)).isInstanceOf(RecordFailure.class);
        }
        var incomplete = new Finding("CUSTOMER", Level.MILD, "폭언·모욕", List.of(12L), "가상", "가상", null);
        assertThatThrownBy(() -> ready(normal, incomplete).validate(input)).isInstanceOf(RecordFailure.class);
    }

    @Test
    void acceptsSeveralNormalFindingsButRejectsContradictoryLevelsForTheSameSide() {
        var dialogue = new Conversation(1, "EMPLOYEE", null, List.of(input.turns().get(0), input.turns().get(1),
                new Line(13, "EMPLOYEE", "확인", "STT")));
        var first = new Finding("EMPLOYEE", Level.NONE, null, List.of(11L), "안내", null, null);
        var second = new Finding("CUSTOMER", Level.NONE, null, List.of(12L), "문의", null, null);
        var last = new Finding("EMPLOYEE", Level.NONE, null, List.of(13L), "확인", null, null);
        var normal = ready(first, second, last);
        normal.validate(dialogue);
        assertThat(Judgment.verdict(normal.level("EMPLOYEE"), normal.level("CUSTOMER"))).isEqualTo("NEITHER");
        var mixed = new Finding("EMPLOYEE", Level.MILD, "폭언·모욕", List.of(13L), "가상", "가상", "가상");
        assertThatThrownBy(() -> ready(first, second, mixed).validate(dialogue)).isInstanceOf(RecordFailure.class);
    }

    @Test
    void preservesHighestLevelOnEachSide() {
        var a = new Finding("EMPLOYEE", Level.SEVERE, "신체 위협·폭력", List.of(11L), "가상", "가상", "가상");
        var b = new Finding("EMPLOYEE", Level.MILD, "폭언·모욕", List.of(11L), "가상", "가상", "가상");
        var c = new Finding("CUSTOMER", Level.CAUTION, "보상·특혜 압박", List.of(12L), "가상", "가상", "가상");
        var result = ready(a, b, c);
        result.validate(input);
        assertThat(result.level("EMPLOYEE")).isEqualTo(Level.SEVERE);
        assertThat(result.level("CUSTOMER")).isEqualTo(Level.CAUTION);
    }

    @Test
    void missingConfigurationDoesNotInventResults() {
        var rules = new com.jinsang.analysis.rule.JsonJudgmentRuleRepository("v1");
        assertThatThrownBy(() -> new SpringAiJudgmentClient("", "", "", rules).evaluate(input))
                .isInstanceOf(RecordFailure.class).hasMessage("ANALYSIS_NOT_CONFIGURED");
    }

    @Test
    void acceptsToolModeFindingsWithRuleIdsAndMildWithoutType() {
        var employeeNormal = new Finding("EMPLOYEE", Level.NONE, null, List.of(11L), "절차 안내", null, null, "G1", null);
        var customerMild = new Finding("CUSTOMER", Level.MILD, null, List.of(12L), "퉁명스러운 재촉", "불편 가능", "대체 표현", "G2", null);
        var result = new Judgment("READY", List.of(employeeNormal, customerMild),
                "요약", "공감", "조언", "예시", null, null, "v1");
        result.validate(input);
        assertThat(Judgment.verdict(result.level("EMPLOYEE"), result.level("CUSTOMER"))).isEqualTo("NEITHER");

        var missingRuleId = new Finding("CUSTOMER", Level.MILD, null, List.of(12L), "재촉", "불편", "대체", null, null);
        assertThatThrownBy(() -> new Judgment("READY", List.of(employeeNormal, missingRuleId),
                "요약", "공감", "조언", "예시", null, null, "v1").validate(input))
                .isInstanceOf(RecordFailure.class).hasMessage("INVALID_ANALYSIS");

        var withManual = new Conversation(2, "EMPLOYEE", null, List.of(
                new Line(11, "EMPLOYEE", "안내", "STT"),
                new Line(12, "CUSTOMER", "보완 설명", "MANUAL")));
        assertThatThrownBy(() -> result.validate(withManual))
                .isInstanceOf(RecordFailure.class).hasMessage("INVALID_ANALYSIS");
    }

    @Test
    void acceptsOnlyMovedNicknamesForAdditionalTypes() {
        for (String code : List.of("v2:A06", "v2:A07", "v2:D05")) {
            String type = code.equals("v2:D05") ? "사생활 침해" : "비신체적 강요·보복 압박";
            assertThat(new Finding("CUSTOMER", Level.CAUTION, type, List.of(12L),
                    "근거", "영향", "대안", null, code).nicknameCode()).isEqualTo(code);
            assertThat(new Finding("CUSTOMER", Level.CAUTION, type, List.of(12L),
                    "근거", "영향", "대안", null, "v2:A01").nicknameCode()).isNull();
        }
    }

    @Test
    void keepsOneMatchingNicknamePerRoleAndDropsBothForSafety() {
        var a = new Finding("EMPLOYEE", Level.CAUTION, "폭언·모욕", List.of(11L), "근거", "영향", "대안", "V1", "v2:B05");
        var b = new Finding("CUSTOMER", Level.CAUTION, "반복 요구·운영 방해", List.of(12L), "근거", "영향", "대안", "D1", "v2:C03");
        var result = ready(a, a, b);
        result.validate(input);
        assertThat(result.displayFindings()).extracting(Finding::nicknameCode)
                .containsExactly("v2:B05", null, "v2:C03");
        assertThat(new Finding("EMPLOYEE", Level.CAUTION, "폭언·모욕", List.of(11L), "근거", "영향", "대안",
                "V1", "B05").nicknameCode()).isEqualTo("v2:B05");
        for (String code : List.of("v2:B09", "v2:A03", "v3:B05", "N01")) {
            assertThat(new Finding("EMPLOYEE", Level.CAUTION, "폭언·모욕", List.of(11L), "근거", "영향", "대안",
                    "V1", code).nicknameCode()).isNull();
        }
        var danger = new Finding("CUSTOMER", Level.SEVERE, "신체 위협·폭력", List.of(12L), "근거", "영향", "대안");
        assertThat(ready(a, danger).displayFindings()).allMatch(f -> f.nicknameCode() == null);
    }

    @Test
    void ignoresMalformedOptionalCodeAndRecognizesOnlyRealIntersections() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var f = json.readValue("""
                {"role":"EMPLOYEE","level":"CAUTION","type":"폭언·모욕","evidenceIds":[11],
                 "nicknameCode":{"unexpected":true},"reason":"근거","impact":"영향","alternative":"대안"}
                """, Finding.class);
        assertThat(f.nicknameCode()).isNull();
        assertThat(f.reason()).isEqualTo("근거");
        var a = turn(Speaker.A, 0, 100);
        assertThat(AnalysisService.overlaps(a, turn(Speaker.B, 90, 120))).isTrue();
        assertThat(AnalysisService.overlaps(a, turn(Speaker.B, 100, 120))).isFalse();
        assertThat(AnalysisService.overlaps(a, turn(Speaker.A, 90, 120))).isFalse();
        assertThat(AnalysisService.overlaps(a, turn(Speaker.B, null, null))).isFalse();
    }

    @Test
    void validatesPrimaryEvidenceAndContextEvidenceIdsAndKeepsLegacyJsonCompatible() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var legacy = json.readValue("""
                {"role":"CUSTOMER","level":"CAUTION","type":"반복 요구·운영 방해","evidenceIds":[12],
                 "reason":"근거","impact":null,"alternative":null,"ruleId":"R1"}
                """, Finding.class);
        assertThat(legacy.primaryEvidence()).isEmpty();
        assertThat(legacy.contextEvidenceIds()).isEmpty();

        var normal = new Finding("EMPLOYEE", Level.NONE, null, List.of(11L), "안내", null, null, "G1", null);
        var withPrimaryAndContext = new Finding("CUSTOMER", Level.CAUTION, "반복 요구·운영 방해", List.of(12L),
                "반복 요구", null, null, "R1", null,
                List.of(new Judgment.PrimaryEvidence(12L, "문의")),
                List.of(11L));
        var valid = new Judgment("READY", List.of(normal, withPrimaryAndContext),
                "요약", "공감", "조언", "예시", null, null, "v1");
        valid.validate(input);

        var badPrimaryTurn = new Finding("CUSTOMER", Level.CAUTION, "반복 요구·운영 방해", List.of(12L),
                "반복 요구", null, null, "R1", null,
                List.of(new Judgment.PrimaryEvidence(11L, "안내")),
                List.of());
        assertThatThrownBy(() -> new Judgment("READY", List.of(normal, badPrimaryTurn),
                "요약", "공감", "조언", "예시", null, null, "v1").validate(input))
                .isInstanceOf(RecordFailure.class).hasMessage("INVALID_ANALYSIS");

        var overlappingContext = new Finding("CUSTOMER", Level.CAUTION, "반복 요구·운영 방해", List.of(12L),
                "반복 요구", null, null, "R1", null,
                List.of(),
                List.of(12L));
        assertThatThrownBy(() -> new Judgment("READY", List.of(normal, overlappingContext),
                "요약", "공감", "조언", "예시", null, null, "v1").validate(input))
                .isInstanceOf(RecordFailure.class).hasMessage("INVALID_ANALYSIS");
    }

    private Utterance turn(Speaker speaker, Integer start, Integer end) {
        return Utterance.of(1, 1, speaker, "예시", UtteranceOrigin.CORRECTED, ReviewStatus.CONFIRMED,
                MaskMode.NONE, start, end, null);
    }

    private Judgment ready(Finding... findings) {
        return new Judgment("READY", List.of(findings), "요약", "공감", "조언", "예시", null, null);
    }
}
