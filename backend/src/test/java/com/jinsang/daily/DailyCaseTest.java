package com.jinsang.daily;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

class DailyCaseTest {
    private final MockHttpServletRequest user1Req = new MockHttpServletRequest("GET", "/api/v1/daily-cases/today");
    private final MockHttpServletRequest user2Req = new MockHttpServletRequest("GET", "/api/v1/daily-cases/today");
    private final MockHttpServletRequest anonReq = new MockHttpServletRequest("GET", "/api/v1/daily-cases/today");
    private final MockHttpServletRequest crossOriginReq = new MockHttpServletRequest("POST", "/api/v1/daily-cases/today/votes");

    private DailyCaseCatalog catalog;
    private DailyCaseController controller;

    @BeforeEach
    void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:daily_" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        db.execute("CREATE TABLE daily_case_vote ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "case_date DATE NOT NULL,"
                + "case_code VARCHAR(32) NOT NULL,"
                + "stage TINYINT NOT NULL,"
                + "member_id BIGINT NOT NULL,"
                + "verdict VARCHAR(16) NOT NULL,"
                + "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,"
                + "UNIQUE (case_date, case_code, stage, member_id))");

        catalog = new DailyCaseCatalog(new ObjectMapper());
        // 2026-12-23 12:00 KST -> 2026-12-23T03:00:00Z
        var fixedClock = Clock.fixed(Instant.parse("2026-12-23T03:00:00Z"), DailyCaseCatalog.KST);
        var service = new DailyCaseService(db, catalog, fixedClock);

        var auth = mock(SessionAuth.class);
        when(auth.authenticatedMemberId(user1Req)).thenReturn(Optional.of(101L));
        when(auth.authenticatedMemberId(user2Req)).thenReturn(Optional.of(202L));
        when(auth.authenticatedMemberId(anonReq)).thenReturn(Optional.empty());
        when(auth.authenticatedMemberId(crossOriginReq)).thenReturn(Optional.of(101L));
        when(auth.isSameOriginMutation(user1Req)).thenReturn(true);
        when(auth.isSameOriginMutation(user2Req)).thenReturn(true);
        when(auth.isSameOriginMutation(anonReq)).thenReturn(true);
        when(auth.isSameOriginMutation(crossOriginReq)).thenReturn(false);

        controller = new DailyCaseController(auth, service);
    }

    @Test
    void loadsFullSyntheticCatalogAndKeepsSpoilersHiddenBeforeVote() {
        assertThat(catalog.size()).isGreaterThanOrEqualTo(14);
        var response = controller.today(null, user1Req);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");

        var view = response.getBody();
        assertThat(view).isNotNull();
        assertThat(view.caseDate()).isEqualTo("2026-12-23");
        assertThat(view.caseCode()).isEqualTo("CASE-01");
        assertThat(view.initialScenario()).contains("30분째").contains("다들 기다리는데 왜 그러세요?");
        assertThat(view.availableDates()).hasSize(7).startsWith("2026-12-23");
        assertThat(view.myStage1Verdict()).isNull();
        assertThat(view.stage1Reveal()).isNull();
        assertThat(view.extraContext()).isNull();
        assertThat(view.myStage2Verdict()).isNull();
        assertThat(view.stage2Reveal()).isNull();
        assertThat(view.disclaimer()).contains("가상 시나리오");
    }

    @Test
    void unlocksStage1RatiosAndExtraContextThenSupportsStage2RejudgmentAcrossUsers() {
        // User 1 votes EMPLOYEE in stage 1
        var after1 = controller.vote(
                new DailyCaseService.VoteRequest("2026-12-23", "CASE-01", 1, "EMPLOYEE"),
                user1Req).getBody();
        assertThat(after1).isNotNull();
        assertThat(after1.myStage1Verdict()).isEqualTo("EMPLOYEE");
        assertThat(after1.stage1Reveal()).isNotNull();
        assertThat(after1.stage1Reveal().judgment().verdict()).isEqualTo("EMPLOYEE");
        assertThat(after1.stage1Reveal().tally().totalVotes()).isEqualTo(1L);
        assertThat(after1.stage1Reveal().tally().percents().get("EMPLOYEE")).isEqualTo(100);
        assertThat(after1.extraContext()).isNotNull();
        assertThat(after1.extraContext().summary()).contains("40분 대기");
        assertThat(after1.stage2Reveal()).isNull();

        // Idempotent repeat of same vote succeeds
        var repeat = controller.vote(
                new DailyCaseService.VoteRequest("2026-12-23", "CASE-01", 1, "EMPLOYEE"),
                user1Req).getBody();
        assertThat(repeat.stage1Reveal().tally().totalVotes()).isEqualTo(1L);

        // Changing already submitted vote is rejected
        assertThatThrownBy(() -> controller.vote(
                new DailyCaseService.VoteRequest("2026-12-23", "CASE-01", 1, "CUSTOMER"),
                user1Req))
                .isInstanceOf(RecordFailure.class)
                .hasMessage("ALREADY_VOTED");

        // User 2 cannot skip directly to stage 2 before stage 1
        assertThatThrownBy(() -> controller.vote(
                new DailyCaseService.VoteRequest("2026-12-23", "CASE-01", 2, "BOTH"),
                user2Req))
                .isInstanceOf(RecordFailure.class)
                .hasMessage("STAGE_1_REQUIRED");

        // User 2 votes BOTH in stage 1 -> 50% EMPLOYEE / 50% BOTH
        var user2Stage1 = controller.vote(
                new DailyCaseService.VoteRequest("2026-12-23", "CASE-01", 1, "BOTH"),
                user2Req).getBody();
        assertThat(user2Stage1.stage1Reveal().tally().totalVotes()).isEqualTo(2L);
        assertThat(user2Stage1.stage1Reveal().tally().percents().get("EMPLOYEE")).isEqualTo(50);
        assertThat(user2Stage1.stage1Reveal().tally().percents().get("BOTH")).isEqualTo(50);

        // User 1 re-judges in stage 2 after extra context
        var after2 = controller.vote(
                new DailyCaseService.VoteRequest("2026-12-23", "CASE-01", 2, "BOTH"),
                user1Req).getBody();
        assertThat(after2.myStage2Verdict()).isEqualTo("BOTH");
        assertThat(after2.stage2Reveal()).isNotNull();
        assertThat(after2.stage2Reveal().judgment().verdict()).isEqualTo("BOTH");
        assertThat(after2.stage2Reveal().judgment().changeNote()).isNotBlank();
        assertThat(after2.stage2Reveal().tally().totalVotes()).isEqualTo(1L);
        assertThat(after2.stage2Reveal().tally().percents().get("BOTH")).isEqualTo(100);
    }

    @Test
    void enforcesAuthSameOriginDateWindowAndInputValidation() {
        assertThatThrownBy(() -> controller.today(null, anonReq)).hasMessage("AUTH_REQUIRED");
        assertThatThrownBy(() -> controller.today("2026-12-24", user1Req)).hasMessage("INVALID_CASE_DATE");
        assertThatThrownBy(() -> controller.today("2026-12-16", user1Req)).hasMessage("INVALID_CASE_DATE");
        assertThatThrownBy(() -> controller.today("not-a-date", user1Req)).hasMessage("INVALID_CASE_DATE");
        assertThat(controller.today("2026-12-22", user1Req).getBody().caseCode()).isNotEqualTo("CASE-01");

        assertThatThrownBy(() -> controller.vote(
                new DailyCaseService.VoteRequest("2026-12-23", "CASE-01", 1, "CUSTOMER"),
                crossOriginReq)).hasMessage("REQUEST_ORIGIN_REJECTED");
        assertThatThrownBy(() -> controller.vote(
                new DailyCaseService.VoteRequest("2026-12-23", "CASE-99", 1, "CUSTOMER"),
                user1Req)).hasMessage("INVALID_CASE_REQUEST");
        assertThatThrownBy(() -> controller.vote(
                new DailyCaseService.VoteRequest("2026-12-23", "CASE-01", 3, "CUSTOMER"),
                user1Req)).hasMessage("INVALID_CASE_REQUEST");
        assertThatThrownBy(() -> controller.vote(
                new DailyCaseService.VoteRequest("2026-12-23", "CASE-01", 1, "INVALID"),
                user1Req)).hasMessage("INVALID_VERDICT");
    }

    @Test
    void largestRemainderPercentagesAlwaysSumTo100() {
        var percents = DailyCaseService.largestRemainderPercents(
                java.util.Map.of("CUSTOMER", 1L, "EMPLOYEE", 1L, "BOTH", 1L, "NEITHER", 0L), 3L);
        assertThat(percents.values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(100);
        assertThat(percents.get("NEITHER")).isEqualTo(0);
    }
}
