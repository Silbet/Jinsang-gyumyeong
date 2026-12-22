package com.jinsang.analysis.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jinsang.transcript.TranscriptRevision;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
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
            Set<String> generalIds = result.stream()
                    .filter(rule -> rule.typeId() == null)
                    .map(JudgmentRule.PublicRule::id)
                    .collect(Collectors.toSet());
            assertThat(generalIds).containsExactlyInAnyOrder("G1", "G2", "G3");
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
                    {"id":"G2","typeId":null,"level":"MILD","when":"재촉","except":"없음","example":"예","evidenceRefs":["B03"]},
                    {"id":"G3","typeId":null,"level":"MILD","when":"부주의","except":"없음","example":"예","evidenceRefs":["B09"]},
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

    @Test
    void failsFastWhenAnyRequiredV1GeneralRuleIsMissingOrHasWrongLevel() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode base;
        try (InputStream in = new ClassPathResource("judgment/rules-v1.json").getInputStream()) {
            base = (ObjectNode) mapper.readTree(in);
        }

        for (String missingId : List.of("G1", "G2", "G3")) {
            ObjectNode copy = base.deepCopy();
            ArrayNode rules = (ArrayNode) copy.get("rules");
            for (int i = rules.size() - 1; i >= 0; i--) {
                if (missingId.equals(rules.get(i).path("id").asText())) {
                    rules.remove(i);
                }
            }
            Resource mutated = jsonResource(mapper.writeValueAsString(copy));
            assertThatIllegalStateException()
                    .as("Removing required general rule %s must fail startup", missingId)
                    .isThrownBy(() -> new JsonJudgmentRuleRepository("v1", new Resource[] {mutated}));
        }

        ObjectNode wrongLevel = base.deepCopy();
        for (JsonNode rule : wrongLevel.get("rules")) {
            if ("G1".equals(rule.path("id").asText())) {
                ((ObjectNode) rule).put("level", "MILD");
            }
        }
        Resource mutatedLevel = jsonResource(mapper.writeValueAsString(wrongLevel));
        assertThatIllegalStateException()
                .isThrownBy(() -> new JsonJudgmentRuleRepository("v1", new Resource[] {mutatedLevel}));
    }

    @Test
    void enforcesRuleVersionMaxLengthForPromptVersionStorageBoundary() {
        String maxAllowed = "v" + "2".repeat(JudgmentRuleSet.MAX_RULE_VERSION_LENGTH - 1);
        String tooLong = "v" + "2".repeat(JudgmentRuleSet.MAX_RULE_VERSION_LENGTH);
        assertThat(maxAllowed).hasSize(27);
        assertThat(tooLong).hasSize(28);

        Resource valid27 = jsonResource("""
                {
                  "ruleVersion": "%s",
                  "types": {"PHYSICAL": "신체 위협"},
                  "rules": [
                    {"id":"G1","typeId":null,"level":"NONE","when":"정상","except":"없음","example":"예","evidenceRefs":["B01"]},
                    {"id":"G2","typeId":null,"level":"MILD","when":"재촉","except":"없음","example":"예","evidenceRefs":["B03"]},
                    {"id":"T1","typeId":"PHYSICAL","level":"SEVERE","when":"위협","except":"인용","example":"예","evidenceRefs":["B11"]}
                  ]
                }
                """.formatted(maxAllowed));
        JsonJudgmentRuleRepository repo = new JsonJudgmentRuleRepository(maxAllowed, new Resource[] {valid27});
        assertThat(repo.getRequiredVersion(maxAllowed).ruleVersion()).isEqualTo(maxAllowed);

        TranscriptRevision okRevision = TranscriptRevision.initialPending(1L, 1, LocalDateTime.now());
        assertThat(okRevision.pinRuleVersionIfAbsent(maxAllowed)).isEqualTo(maxAllowed);

        Resource invalid28 = jsonResource("""
                {
                  "ruleVersion": "%s",
                  "types": {"PHYSICAL": "신체 위협"},
                  "rules": [
                    {"id":"G1","typeId":null,"level":"NONE","when":"정상","except":"없음","example":"예","evidenceRefs":["B01"]},
                    {"id":"G2","typeId":null,"level":"MILD","when":"재촉","except":"없음","example":"예","evidenceRefs":["B03"]},
                    {"id":"T1","typeId":"PHYSICAL","level":"SEVERE","when":"위협","except":"인용","example":"예","evidenceRefs":["B11"]}
                  ]
                }
                """.formatted(tooLong));
        assertThatIllegalStateException()
                .isThrownBy(() -> new JsonJudgmentRuleRepository(tooLong, new Resource[] {invalid28}));

        TranscriptRevision rejectedRevision = TranscriptRevision.initialPending(1L, 1, LocalDateTime.now());
        assertThatIllegalArgumentException()
                .isThrownBy(() -> rejectedRevision.pinRuleVersionIfAbsent(tooLong));
    }

    private static Resource jsonResource(String json) {
        return new ByteArrayResource(json.getBytes(StandardCharsets.UTF_8));
    }
}
