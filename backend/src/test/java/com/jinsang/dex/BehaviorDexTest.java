package com.jinsang.dex;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Optional;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

class BehaviorDexTest {
    private final MockHttpServletRequest user1Req = new MockHttpServletRequest("GET", "/api/v1/behavior-dex");
    private final MockHttpServletRequest user2Req = new MockHttpServletRequest("GET", "/api/v1/behavior-dex");
    private final MockHttpServletRequest anonReq = new MockHttpServletRequest("GET", "/api/v1/behavior-dex");
    private final MockHttpServletRequest crossOriginReq = new MockHttpServletRequest("POST", "/api/v1/behavior-dex/A01/quiz");

    private BehaviorDexCatalog catalog;
    private BehaviorDexController controller;

    @BeforeEach
    void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:dex_" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        db.execute("CREATE TABLE behavior_dex_unlock ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "member_id BIGINT NOT NULL,"
                + "behavior_code VARCHAR(16) NOT NULL,"
                + "unlocked_via VARCHAR(16) NOT NULL,"
                + "unlocked_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,"
                + "UNIQUE (member_id, behavior_code))");

        catalog = new BehaviorDexCatalog(new ObjectMapper());
        var service = new BehaviorDexService(db, catalog);

        var auth = mock(SessionAuth.class);
        when(auth.authenticatedMemberId(user1Req)).thenReturn(Optional.of(11L));
        when(auth.authenticatedMemberId(user2Req)).thenReturn(Optional.of(22L));
        when(auth.authenticatedMemberId(anonReq)).thenReturn(Optional.empty());
        when(auth.authenticatedMemberId(crossOriginReq)).thenReturn(Optional.of(11L));
        when(auth.isSameOriginMutation(user1Req)).thenReturn(true);
        when(auth.isSameOriginMutation(user2Req)).thenReturn(true);
        when(auth.isSameOriginMutation(anonReq)).thenReturn(true);
        when(auth.isSameOriginMutation(crossOriginReq)).thenReturn(false);

        controller = new BehaviorDexController(auth, service);
    }

    @Test
    void loadsAll42EntriesAndKeepsLockedDetailsSealedUntilQuizSolved() {
        var response = controller.list(user1Req);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var dex = response.getBody();
        assertThat(dex).isNotNull();
        assertThat(dex.totalCount()).isEqualTo(42);
        assertThat(dex.unlockedCount()).isZero();
        assertThat(dex.completionPercent()).isZero();
        assertThat(dex.categories()).hasSize(6);
        assertThat(dex.categories().get(4).totalCount()).isEqualTo(6);
        assertThat(dex.categories().get(5).totalCount()).isEqualTo(4);
        assertThat(dex.items()).hasSize(42);
        assertThat(dex.disclaimer()).contains("낙인찍기 위한 분류가 아니라");

        var a01 = dex.items().get(0);
        assertThat(a01.code()).isEqualTo("A01");
        assertThat(a01.name()).isEqualTo("나만예외 대왕");
        assertThat(a01.ruleIds()).containsExactly("P1", "P2");
        assertThat(a01.severityLevel()).isEqualTo("CAUTION");
        assertThat(a01.safetyAlert()).isFalse();
        assertThat(a01.unlocked()).isFalse();
        assertThat(a01.ruleBasis()).isNull();
        assertThat(a01.traits()).isNull();
        assertThat(a01.trickyCase()).isNull();
        assertThat(a01.responseGuide()).isNull();
        assertThat(a01.quizOptions()).hasSize(3);

        var f01 = dex.items().stream().filter(i -> "F01".equals(i.code())).findFirst().orElseThrow();
        assertThat(f01.safetyAlert()).isTrue();
        assertThat(f01.severityLevel()).isEqualTo("SEVERE");
        assertThat(f01.iconKey()).isNotEqualTo("sprite");
        assertThat(f01.ruleIds()).containsExactly("T1", "T3");
    }

    @Test
    void aligns100PercentWithAuthoritativeJudgmentRulesV1() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode rulesRoot;
        try (InputStream in = new ClassPathResource("judgment/rules-v1.json").getInputStream()) {
            rulesRoot = mapper.readTree(in);
        }
        Set<String> allRuleIds = new HashSet<>();
        Set<String> requiredProblemRules = new HashSet<>();
        for (JsonNode rule : rulesRoot.path("rules")) {
            String id = rule.path("id").asText();
            allRuleIds.add(id);
            if (!rule.path("typeId").isNull()) {
                requiredProblemRules.add(id);
            }
        }

        Set<String> coveredRuleIds = new HashSet<>();
        for (BehaviorDexCatalog.BehaviorEntry entry : catalog.all()) {
            for (String ruleId : entry.ruleIds()) {
                assertThat(allRuleIds)
                        .as("Dex entry %s references unknown ruleId %s", entry.code(), ruleId)
                        .contains(ruleId);
                coveredRuleIds.add(ruleId);
            }
            if ("SEVERE".equals(entry.severityLevel())) {
                assertThat(entry.safetyAlert()).isTrue();
                assertThat(entry.iconKey()).isNotEqualTo("sprite");
            }
        }
        assertThat(coveredRuleIds)
                .as("All 16 problem rules in rules-v1.json must be covered by Behavior Dex")
                .containsAll(requiredProblemRules);
    }

    @Test
    void unlocksOriginalAndExtendedEntriesPerMemberAndIsIdempotentOnReview() {
        var entry = catalog.findByCode("A01").orElseThrow();
        int wrongIndex = (entry.quiz().correctIndex() + 1) % 3;

        // Wrong answer returns hint without unlocking
        var wrong = controller.submitQuiz("A01", new BehaviorDexService.QuizSubmitRequest(wrongIndex), user1Req).getBody();
        assertThat(wrong).isNotNull();
        assertThat(wrong.correct()).isFalse();
        assertThat(wrong.unlocked()).isFalse();
        assertThat(wrong.hint()).isNotBlank().isNotEqualTo(entry.trickyCase().distinction());
        assertThat(wrong.explanation()).isNull();
        assertThat(wrong.dex()).isNull();
        assertThat(wrong.dex()).isNull();

        // Correct answer unlocks A01 and computes overall + category completion rates
        var right = controller.submitQuiz("A01",
                new BehaviorDexService.QuizSubmitRequest(entry.quiz().correctIndex()), user1Req).getBody();
        assertThat(right).isNotNull();
        assertThat(right.correct()).isTrue();
        assertThat(right.newlyUnlocked()).isTrue();
        assertThat(right.unlocked()).isTrue();
        assertThat(right.explanation()).isNotBlank();
        assertThat(right.dex()).isNotNull();
        assertThat(right.dex().unlockedCount()).isEqualTo(1);
        assertThat(right.dex().completionPercent()).isEqualTo(2);
        assertThat(right.dex().categories().get(0).unlockedCount()).isEqualTo(1);
        assertThat(right.dex().categories().get(0).completionPercent()).isEqualTo(13);

        var unlockedA01 = right.dex().items().get(0);
        assertThat(unlockedA01.unlocked()).isTrue();
        assertThat(unlockedA01.ruleBasis()).isNotBlank();
        assertThat(unlockedA01.traits()).hasSize(2);
        assertThat(unlockedA01.trickyCase()).isNotNull();
        assertThat(unlockedA01.responseGuide().samplePhrase()).isNotBlank();

        // Extended safety-alert entry F02 (S1 sexual harassment) unlocks cleanly
        var f02 = catalog.findByCode("F02").orElseThrow();
        var rightF02 = controller.submitQuiz("F02",
                new BehaviorDexService.QuizSubmitRequest(f02.quiz().correctIndex()), user1Req).getBody();
        assertThat(rightF02).isNotNull();
        assertThat(rightF02.correct()).isTrue();
        assertThat(rightF02.newlyUnlocked()).isTrue();
        assertThat(rightF02.dex().unlockedCount()).isEqualTo(2);
        assertThat(rightF02.dex().categories().get(5).unlockedCount()).isEqualTo(1);
        assertThat(rightF02.dex().categories().get(5).completionPercent()).isEqualTo(25);

        // Repeat correct submission for review is idempotent
        var review = controller.submitQuiz("A01",
                new BehaviorDexService.QuizSubmitRequest(entry.quiz().correctIndex()), user1Req).getBody();
        assertThat(review.correct()).isTrue();
        assertThat(review.newlyUnlocked()).isFalse();
        assertThat(review.dex().unlockedCount()).isEqualTo(2);

        // User 2 progress remains isolated
        assertThat(controller.list(user2Req).getBody().unlockedCount()).isZero();
    }

    @Test
    void enforcesAuthSameOriginAndInputValidation() {
        assertThatThrownBy(() -> controller.list(anonReq)).hasMessage("AUTH_REQUIRED");
        assertThatThrownBy(() -> controller.submitQuiz("A01",
                new BehaviorDexService.QuizSubmitRequest(0), crossOriginReq))
                .hasMessage("REQUEST_ORIGIN_REJECTED");
        for (String code : List.of("a01", " A01", "E07", "F05")) {
            assertThatThrownBy(() -> controller.submitQuiz(code,
                    new BehaviorDexService.QuizSubmitRequest(0), user1Req))
                    .hasMessage("INVALID_DEX_REQUEST");
        }
        assertThatThrownBy(() -> controller.submitQuiz("Z99",
                new BehaviorDexService.QuizSubmitRequest(0), user1Req))
                .isInstanceOf(RecordFailure.class)
                .hasMessage("INVALID_DEX_REQUEST");
        assertThatThrownBy(() -> controller.submitQuiz("A01",
                new BehaviorDexService.QuizSubmitRequest(5), user1Req))
                .hasMessage("INVALID_DEX_REQUEST");
        assertThatThrownBy(() -> controller.submitQuiz("A01", null, user1Req))
                .hasMessage("INVALID_DEX_REQUEST");
        assertThat(controller.unreadable().getStatusCode().value()).isEqualTo(400);
    }
}
