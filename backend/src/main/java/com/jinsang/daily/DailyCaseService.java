package com.jinsang.daily;

import com.jinsang.recording.RecordFailure;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class DailyCaseService {
    static final List<String> VERDICTS = List.of("CUSTOMER", "EMPLOYEE", "BOTH", "NEITHER");
    private static final Set<String> VERDICT_SET = Set.copyOf(VERDICTS);
    private static final String DISCLAIMER =
            "오늘의 진상 사건은 실제 이용자 녹음이 아닌 100% 가상 시나리오로 구성되었으며, AI 판정은 참고용이에요.";

    private final JdbcTemplate jdbc;
    private final DailyCaseCatalog catalog;
    private final Clock clock;

    @Autowired
    DailyCaseService(JdbcTemplate jdbc, DailyCaseCatalog catalog) {
        this(jdbc, catalog, Clock.system(DailyCaseCatalog.KST));
    }

    DailyCaseService(JdbcTemplate jdbc, DailyCaseCatalog catalog, Clock clock) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.clock = clock;
    }

    DailyCaseView readCase(long memberId, String rawDate) {
        LocalDate today = LocalDate.now(clock.withZone(DailyCaseCatalog.KST));
        LocalDate caseDate = catalog.resolveDate(rawDate, today);
        DailyCaseCatalog.DailyCaseEntry entry = catalog.caseFor(caseDate);
        return buildView(memberId, today, caseDate, entry);
    }

    DailyCaseView vote(long memberId, VoteRequest request) {
        if (request == null) {
            throw new RecordFailure(400, "INVALID_CASE_REQUEST");
        }
        LocalDate today = LocalDate.now(clock.withZone(DailyCaseCatalog.KST));
        LocalDate caseDate = catalog.resolveDate(request.caseDate(), today);
        DailyCaseCatalog.DailyCaseEntry entry = catalog.caseFor(caseDate);

        if (request.caseCode() == null || !entry.code().equals(request.caseCode().trim())) {
            throw new RecordFailure(400, "INVALID_CASE_REQUEST");
        }
        if (request.stage() == null || (request.stage() != 1 && request.stage() != 2)) {
            throw new RecordFailure(400, "INVALID_CASE_REQUEST");
        }
        if (request.verdict() == null || !VERDICT_SET.contains(request.verdict())) {
            throw new RecordFailure(400, "INVALID_VERDICT");
        }

        int stage = request.stage();
        String verdict = request.verdict();
        Map<Integer, String> existing = memberVotes(memberId, caseDate, entry.code());

        if (stage == 2 && !existing.containsKey(1)) {
            throw new RecordFailure(409, "STAGE_1_REQUIRED");
        }
        String current = existing.get(stage);
        if (current != null) {
            if (!current.equals(verdict)) {
                throw new RecordFailure(409, "ALREADY_VOTED");
            }
            return buildView(memberId, today, caseDate, entry);
        }

        try {
            jdbc.update("""
                    INSERT INTO daily_case_vote (case_date, case_code, stage, member_id, verdict)
                    VALUES (?, ?, ?, ?, ?)
                    """, caseDate, entry.code(), stage, memberId, verdict);
        } catch (DataIntegrityViolationException ex) {
            String raced = memberVotes(memberId, caseDate, entry.code()).get(stage);
            if (raced != null && !raced.equals(verdict)) {
                throw new RecordFailure(409, "ALREADY_VOTED");
            }
            if (raced == null) {
                throw new RecordFailure(409, "INVALID_CASE_REQUEST");
            }
        }
        return buildView(memberId, today, caseDate, entry);
    }

    private DailyCaseView buildView(long memberId, LocalDate today, LocalDate caseDate,
                                    DailyCaseCatalog.DailyCaseEntry entry) {
        Map<Integer, String> mine = memberVotes(memberId, caseDate, entry.code());
        String myStage1 = mine.get(1);
        String myStage2 = mine.get(2);

        // Spoiler-free: hide AI judgment, user ratios, and extra context until stage 1 vote is cast.
        StageReveal stage1Reveal = myStage1 == null
                ? null
                : new StageReveal(entry.stage1Judgment(), tally(caseDate, entry.code(), 1));
        DailyCaseCatalog.ExtraContext extraContext = myStage1 == null ? null : entry.extraContext();
        StageReveal stage2Reveal = myStage2 == null
                ? null
                : new StageReveal(entry.stage2Judgment(), tally(caseDate, entry.code(), 2));

        List<String> availableDates = catalog.recentDates(today).stream().map(LocalDate::toString).toList();
        return new DailyCaseView(
                caseDate.toString(),
                today.toString(),
                availableDates,
                entry.code(),
                entry.category(),
                entry.title(),
                entry.initialScenario(),
                entry.initialDialogue(),
                myStage1,
                stage1Reveal,
                extraContext,
                myStage2,
                stage2Reveal,
                DISCLAIMER);
    }

    private Map<Integer, String> memberVotes(long memberId, LocalDate caseDate, String caseCode) {
        Map<Integer, String> result = new LinkedHashMap<>();
        jdbc.query("""
                SELECT stage, verdict
                  FROM daily_case_vote
                 WHERE case_date = ? AND case_code = ? AND member_id = ?
                """, rows -> {
            result.put(rows.getInt("stage"), rows.getString("verdict"));
        }, caseDate, caseCode, memberId);
        return result;
    }

    private VoteTally tally(LocalDate caseDate, String caseCode, int stage) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String v : VERDICTS) {
            counts.put(v, 0L);
        }
        jdbc.query("""
                SELECT verdict, COUNT(*) AS vote_count
                  FROM daily_case_vote
                 WHERE case_date = ? AND case_code = ? AND stage = ?
                 GROUP BY verdict
                """, rows -> {
            String v = rows.getString("verdict");
            if (counts.containsKey(v)) {
                counts.put(v, rows.getLong("vote_count"));
            }
        }, caseDate, caseCode, stage);

        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        Map<String, Integer> percents = largestRemainderPercents(counts, total);
        return new VoteTally(total, counts, percents);
    }

    static Map<String, Integer> largestRemainderPercents(Map<String, Long> counts, long total) {
        Map<String, Integer> percents = new LinkedHashMap<>();
        if (total <= 0) {
            for (String v : VERDICTS) {
                percents.put(v, 0);
            }
            return percents;
        }
        record Share(String verdict, int floor, double remainder, int order) {}
        List<Share> shares = new java.util.ArrayList<>(VERDICTS.size());
        int sum = 0;
        for (int i = 0; i < VERDICTS.size(); i++) {
            String v = VERDICTS.get(i);
            double exact = counts.getOrDefault(v, 0L) * 100.0 / total;
            int floor = (int) Math.floor(exact);
            sum += floor;
            shares.add(new Share(v, floor, exact - floor, i));
            percents.put(v, floor);
        }
        int remaining = 100 - sum;
        shares.stream()
                .sorted(Comparator.comparingDouble(Share::remainder).reversed().thenComparingInt(Share::order))
                .limit(Math.max(0, remaining))
                .forEach(s -> percents.put(s.verdict(), percents.get(s.verdict()) + 1));
        return percents;
    }

    public record VoteRequest(String caseDate, String caseCode, Integer stage, String verdict) {}

    public record VoteTally(long totalVotes, Map<String, Long> counts, Map<String, Integer> percents) {}

    public record StageReveal(DailyCaseCatalog.StageJudgment judgment, VoteTally tally) {}

    public record DailyCaseView(String caseDate, String todayDate, List<String> availableDates,
                                String caseCode, String category, String title, String initialScenario,
                                List<DailyCaseCatalog.DialogueLine> initialDialogue,
                                String myStage1Verdict, StageReveal stage1Reveal,
                                DailyCaseCatalog.ExtraContext extraContext,
                                String myStage2Verdict, StageReveal stage2Reveal,
                                String disclaimer) {}
}
