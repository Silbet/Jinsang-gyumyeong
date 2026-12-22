package com.jinsang.analysis.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;

class JudgmentRuleRepositoryTest {

    @Test
    void loadsValidatedV1RulesAndCoversAll256TypeCombinations() {
        JsonJudgmentRuleRepository repository = new JsonJudgmentRuleRepository("v1");
        assertThat(repository.currentVersion()).isEqualTo("v1");

        JudgmentRuleSet ruleSet = repository.getRequiredVersion("v1");
        assertThat(ruleSet.types()).hasSize(8);
        assertThat(ruleSet.rules()).hasSize(19);

        List<String> allTypes = new ArrayList<>(ruleSet.types().keySet());
        for (int mask = 0; mask < 256; mask++) {
            List<String> subset = new ArrayList<>();
            for (int i = 0; i < allTypes.size(); i++) {
                if ((mask & (1 << i)) != 0) {
                    subset.add(allTypes.get(i));
                }
            }
            List<JudgmentRule.PublicRule> result = ruleSet.lookup(subset);
            Set<String> returnedTypes = result.stream()
                    .map(JudgmentRule.PublicRule::typeId)
                    .filter(type -> type != null)
                    .collect(Collectors.toSet());
            assertThat(returnedTypes).containsExactlyInAnyOrderElementsOf(subset);
            assertThat(result).anyMatch(rule -> "G1".equals(rule.id()) && rule.typeId() == null);
        }

        assertThatIllegalArgumentException().isThrownBy(() -> ruleSet.lookup(List.of("UNKNOWN")));
        assertThatIllegalArgumentException().isThrownBy(() -> ruleSet.lookup(List.of("PHYSICAL", "PHYSICAL")));
    }

    @Test
    void failsFastOnInvalidOrDuplicateRuleFiles() {
        Resource duplicateRuleId = jsonResource("""
                {
                  "ruleVersion": "v1",
                  "types": {"PHYSICAL": "신체 위협"},
                  "rules": [
                    {"id":"G1","typeId":null,"level":"NONE","when":"정상","except":"없음","example":"예","evidenceRefs":["B01"]},
                    {"id":"G1","typeId":"PHYSICAL","level":"SEVERE","when":"위협","except":"인용","example":"예","evidenceRefs":["B11"]}
                  ]
                }
                """);
        assertThatIllegalStateException()
                .isThrownBy(() -> new JsonJudgmentRuleRepository("v1", new Resource[] {duplicateRuleId}));

        Resource unregisteredType = jsonResource("""
                {
                  "ruleVersion": "v1",
                  "types": {"PHYSICAL": "신체 위협"},
                  "rules": [
                    {"id":"T1","typeId":"NOT_REGISTERED","level":"SEVERE","when":"위협","except":"인용","example":"예","evidenceRefs":["B11"]}
                  ]
                }
                """);
        assertThatIllegalStateException()
                .isThrownBy(() -> new JsonJudgmentRuleRepository("v1", new Resource[] {unregisteredType}));

        Resource generalWithTypeId = jsonResource("""
                {
                  "ruleVersion": "v1",
                  "types": {"PHYSICAL": "신체 위협"},
                  "rules": [
                    {"id":"G2","typeId":"PHYSICAL","level":"MILD","when":"재촉","except":"없음","example":"예","evidenceRefs":["B03"]},
                    {"id":"T1","typeId":"PHYSICAL","level":"SEVERE","when":"위협","except":"인용","example":"예","evidenceRefs":["B11"]}
                  ]
                }
                """);
        assertThatIllegalStateException()
                .isThrownBy(() -> new JsonJudgmentRuleRepository("v1", new Resource[] {generalWithTypeId}));

        Resource validV1 = jsonResource("""
                {
                  "ruleVersion": "v1",
                  "types": {"PHYSICAL": "신체 위협"},
                  "rules": [
                    {"id":"G1","typeId":null,"level":"NONE","when":"정상","except":"없음","example":"예","evidenceRefs":["B01"]},
                    {"id":"T1","typeId":"PHYSICAL","level":"SEVERE","when":"위협","except":"인용","example":"예","evidenceRefs":["B11"]}
                  ]
                }
                """);
        assertThatIllegalStateException()
                .isThrownBy(() -> new JsonJudgmentRuleRepository("v1", new Resource[] {validV1, validV1}));

        Resource nullRuleEntry = jsonResource("""
                {
                  "ruleVersion": "v1",
                  "types": {"PHYSICAL": "신체 위협"},
                  "rules": [null]
                }
                """);
        assertThatIllegalStateException()
                .isThrownBy(() -> new JsonJudgmentRuleRepository("v1", new Resource[] {nullRuleEntry}));

        Resource nullEvidenceRef = jsonResource("""
                {
                  "ruleVersion": "v1",
                  "types": {"PHYSICAL": "신체 위협"},
                  "rules": [
                    {"id":"T1","typeId":"PHYSICAL","level":"SEVERE","when":"위협","except":"인용","example":"예","evidenceRefs":[null]}
                  ]
                }
                """);
        assertThatIllegalStateException()
                .isThrownBy(() -> new JsonJudgmentRuleRepository("v1", new Resource[] {nullEvidenceRef}));
    }

    private static Resource jsonResource(String json) {
        return new ByteArrayResource(json.getBytes(StandardCharsets.UTF_8));
    }
}
