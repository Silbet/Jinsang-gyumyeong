package com.jinsang.worldcup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.support.TransactionTemplate;

class WorldcupTest {
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-23T06:00:00Z"), WorldcupCatalog.KST);

    private final MockHttpServletRequest user1Req = new MockHttpServletRequest("POST", "/api/v1/worldcup/current/complete");
    private final MockHttpServletRequest user2Req = new MockHttpServletRequest("POST", "/api/v1/worldcup/current/complete");
    private final MockHttpServletRequest anonReq = new MockHttpServletRequest("GET", "/api/v1/worldcup/current");
    private final MockHttpServletRequest crossOriginReq = new MockHttpServletRequest("POST", "/api/v1/worldcup/current/complete");

    private WorldcupCatalog catalog;
    private WorldcupController controller;

    @BeforeEach
    void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:wc_" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        db.execute("CREATE TABLE worldcup_entry ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "season_week VARCHAR(10) NOT NULL,"
                + "season_code VARCHAR(32) NOT NULL,"
                + "member_id BIGINT NOT NULL,"
                + "winner_code VARCHAR(32) NOT NULL,"
                + "runner_up_code VARCHAR(32) NOT NULL,"
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,"
                + "UNIQUE (season_week, season_code, member_id))");
        db.execute("CREATE TABLE worldcup_match_pick ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "entry_id BIGINT NOT NULL,"
                + "season_week VARCHAR(10) NOT NULL,"
                + "season_code VARCHAR(32) NOT NULL,"
                + "round_size TINYINT NOT NULL,"
                + "winner_code VARCHAR(32) NOT NULL,"
                + "loser_code VARCHAR(32) NOT NULL)");

        catalog = new WorldcupCatalog(new ObjectMapper());
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var service = new WorldcupService(db, tx, catalog, FIXED_CLOCK);

        var auth = mock(SessionAuth.class);
        when(auth.authenticatedMemberId(user1Req)).thenReturn(Optional.of(101L));
        when(auth.authenticatedMemberId(user2Req)).thenReturn(Optional.of(202L));
        when(auth.authenticatedMemberId(anonReq)).thenReturn(Optional.empty());
        when(auth.authenticatedMemberId(crossOriginReq)).thenReturn(Optional.of(101L));
        when(auth.isSameOriginMutation(user1Req)).thenReturn(true);
        when(auth.isSameOriginMutation(user2Req)).thenReturn(true);
        when(auth.isSameOriginMutation(anonReq)).thenReturn(true);
        when(auth.isSameOriginMutation(crossOriginReq)).thenReturn(false);

        controller = new WorldcupController(auth, service);
    }

    @Test
    void loads4WorkplaceSeasonsWith16ContendersAlignedWithRulesV1AndRecent4Weeks() throws Exception {
        JsonNode rulesRoot;
        try (InputStream in = new ClassPathResource("judgment/rules-v1.json").getInputStream()) {
            rulesRoot = new ObjectMapper().readTree(in);
        }
        Set<String> validRules = new HashSet<>();
        for (JsonNode rule : rulesRoot.path("rules")) {
            validRules.add(rule.path("id").asText());
        }
        assertThat(catalog.allSeasons()).hasSize(4);
        for (var season : catalog.allSeasons()) {
            assertThat(season.contenders()).hasSize(16);
            for (var c : season.contenders()) {
                assertThat(validRules).contains(c.ruleId());
            }
        }

        var view = controller.current(null, user1Req).getBody();
        assertThat(view).isNotNull();
        assertThat(view.seasonWeek()).isEqualTo("2026-W52");
        assertThat(view.weekLabel()).isEqualTo("2026년 52주차");
        assertThat(view.weekRangeLabel()).isEqualTo("12.21(월) ~ 12.27(일)");
        assertThat(view.availableWeeks()).hasSize(4);
        assertThat(view.contenders()).hasSize(16);
        assertThat(view.myResult()).isNull();
        assertThat(view.stats().totalParticipants()).isZero();
    }

    @Test
    void persists15MatchBracketComputesStatsIsIdempotentAndRejectsOverwrite() {
        var view = controller.current(null, user1Req).getBody();
        assertThat(view).isNotNull();
        var codes = view.contenders().stream().map(WorldcupCatalog.Contender::code).toList();

        // User 1 picks index 0 as champion, index 8 as runner-up
        var req1 = buildCompleteRequest(view.seasonWeek(), view.seasonCode(), codes, true);
        var res1 = controller.complete(req1, user1Req).getBody();
        assertThat(res1).isNotNull();
        assertThat(res1.myResult().winnerCode()).isEqualTo(codes.get(0));
        assertThat(res1.myResult().runnerUpCode()).isEqualTo(codes.get(8));
        assertThat(res1.stats().totalParticipants()).isEqualTo(1);
        assertThat(res1.stats().ranking().get(0).code()).isEqualTo(codes.get(0));
        assertThat(res1.stats().ranking().get(0).championPercent()).isEqualTo(100);
        assertThat(res1.stats().ranking().get(0).winRatePercent()).isEqualTo(100);

        // Idempotent replay with same winner/runner-up succeeds
        var replay = controller.complete(req1, user1Req).getBody();
        assertThat(replay.stats().totalParticipants()).isEqualTo(1);

        // Different winner by same member for same week is rejected with 409
        var reqDifferent = buildCompleteRequest(view.seasonWeek(), view.seasonCode(), codes, false);
        assertThatThrownBy(() -> controller.complete(reqDifferent, user1Req))
                .isInstanceOf(RecordFailure.class)
                .hasMessage("ALREADY_COMPLETED");

        // User 2 picks index 15 as champion -> 50% / 50% split summing cleanly to 100
        var res2 = controller.complete(reqDifferent, user2Req).getBody();
        assertThat(res2.stats().totalParticipants()).isEqualTo(2);
        int sumPercents = res2.stats().ranking().stream().mapToInt(WorldcupService.ContenderRank::championPercent).sum();
        assertThat(sumPercents).isEqualTo(100);
    }

    @Test
    void rejectsTamperedBracketsOutOfRangeWeeksAndUnauthorizedCalls() {
        var view = controller.current(null, user1Req).getBody();
        var codes = view.contenders().stream().map(WorldcupCatalog.Contender::code).toList();
        var validReq = buildCompleteRequest(view.seasonWeek(), view.seasonCode(), codes, true);

        // Auth & Same-Origin
        assertThatThrownBy(() -> controller.current(null, anonReq)).hasMessage("AUTH_REQUIRED");
        assertThatThrownBy(() -> controller.complete(validReq, crossOriginReq)).hasMessage("REQUEST_ORIGIN_REJECTED");

        // Invalid / future / too-old week
        assertThatThrownBy(() -> controller.current("2027-W01", user1Req)).hasMessage("INVALID_WORLDCUP_REQUEST");
        assertThatThrownBy(() -> controller.current("2026-W40", user1Req)).hasMessage("INVALID_WORLDCUP_REQUEST");
        assertThatThrownBy(() -> controller.current("bad-week", user1Req)).hasMessage("INVALID_WORLDCUP_REQUEST");

        // Forged final winner that didn't match round-2 match
        var wrongWinner = new WorldcupService.CompleteRequest(
                view.seasonWeek(), view.seasonCode(), codes.get(1), codes.get(8), validReq.matches());
        assertThatThrownBy(() -> controller.complete(wrongWinner, user1Req)).hasMessage("INVALID_WORLDCUP_REQUEST");

        // Truncated matches list
        var shortMatches = new WorldcupService.CompleteRequest(
                view.seasonWeek(), view.seasonCode(), codes.get(0), codes.get(8), validReq.matches().subList(0, 10));
        assertThatThrownBy(() -> controller.complete(shortMatches, user1Req)).hasMessage("INVALID_WORLDCUP_REQUEST");

        assertThat(controller.unreadable().getStatusCode().value()).isEqualTo(400);
    }

    static WorldcupService.CompleteRequest buildCompleteRequest(
            String seasonWeek, String seasonCode, List<String> codes, boolean pickLeft) {
        List<WorldcupService.MatchPick> picks = new ArrayList<>(15);
        List<String> pool = new ArrayList<>(codes);
        for (int round : new int[] {16, 8, 4, 2}) {
            List<String> next = new ArrayList<>(round / 2);
            for (int i = 0; i < round; i += 2) {
                String a = pool.get(i);
                String b = pool.get(i + 1);
                String winner = pickLeft ? a : b;
                String loser = pickLeft ? b : a;
                picks.add(new WorldcupService.MatchPick(round, winner, loser));
                next.add(winner);
            }
            pool = next;
        }
        var finalMatch = picks.get(picks.size() - 1);
        return new WorldcupService.CompleteRequest(
                seasonWeek, seasonCode, finalMatch.winnerCode(), finalMatch.loserCode(), picks);
    }
}
