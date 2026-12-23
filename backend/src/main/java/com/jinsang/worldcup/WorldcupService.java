package com.jinsang.worldcup;

import com.jinsang.recording.RecordFailure;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class WorldcupService {
    private static final int TOTAL_MATCHES = 15;
    private static final String DISCLAIMER =
            "주간 진상 월드컵은 매주(월~일) 직종별 테마로 열리는 100% 가상 16강 콘텐츠예요. 전체 이용자 통계는 참고용으로 즐겨 주세요.";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final WorldcupCatalog catalog;
    private final Clock clock;

    @Autowired
    WorldcupService(JdbcTemplate jdbc, TransactionTemplate tx, WorldcupCatalog catalog) {
        this(jdbc, tx, catalog, Clock.system(WorldcupCatalog.KST));
    }

    WorldcupService(JdbcTemplate jdbc, TransactionTemplate tx, WorldcupCatalog catalog, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.catalog = catalog;
        this.clock = clock;
    }

    WorldcupView readSeason(long memberId, String rawWeek) {
        LocalDate today = LocalDate.now(clock.withZone(WorldcupCatalog.KST));
        LocalDate monday = catalog.resolveWeekMonday(rawWeek, today);
        WorldcupCatalog.Season season = catalog.seasonForMonday(monday);
        return buildView(memberId, today, monday, season);
    }

    WorldcupView complete(long memberId, CompleteRequest request) {
        if (request == null || request.matches() == null) {
            throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
        }
        LocalDate today = LocalDate.now(clock.withZone(WorldcupCatalog.KST));
        LocalDate monday = catalog.resolveWeekMonday(request.seasonWeek(), today);
        String weekKey = catalog.weekKey(monday);
        WorldcupCatalog.Season season = catalog.seasonForMonday(monday);
        if (request.seasonCode() == null || !season.code().equals(request.seasonCode().trim())) {
            throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
        }

        List<MatchPick> verifiedMatches = validateBracket(season, request);

        MyResult existing = findMyResult(memberId, weekKey, season.code());
        if (existing != null) {
            if (existing.winnerCode().equals(request.winnerCode().trim())
                    && existing.runnerUpCode().equals(request.runnerUpCode().trim())) {
                return buildView(memberId, today, monday, season);
            }
            throw new RecordFailure(409, "ALREADY_COMPLETED");
        }

        try {
            tx.executeWithoutResult(status -> {
                KeyHolder keyHolder = new GeneratedKeyHolder();
                jdbc.update(con -> {
                    PreparedStatement ps = con.prepareStatement("""
                            INSERT INTO worldcup_entry (season_week, season_code, member_id, winner_code, runner_up_code)
                            VALUES (?, ?, ?, ?, ?)
                            """, new String[] {"id"});
                    ps.setString(1, weekKey);
                    ps.setString(2, season.code());
                    ps.setLong(3, memberId);
                    ps.setString(4, request.winnerCode().trim());
                    ps.setString(5, request.runnerUpCode().trim());
                    return ps;
                }, keyHolder);
                long entryId = extractGeneratedId(keyHolder);
                for (MatchPick pick : verifiedMatches) {
                    jdbc.update("""
                            INSERT INTO worldcup_match_pick (entry_id, season_week, season_code, round_size, winner_code, loser_code)
                            VALUES (?, ?, ?, ?, ?, ?)
                            """, entryId, weekKey, season.code(), pick.roundSize(), pick.winnerCode(), pick.loserCode());
                }
            });
        } catch (DataIntegrityViolationException ex) {
            MyResult raced = findMyResult(memberId, weekKey, season.code());
            if (raced != null
                    && raced.winnerCode().equals(request.winnerCode().trim())
                    && raced.runnerUpCode().equals(request.runnerUpCode().trim())) {
                return buildView(memberId, today, monday, season);
            }
            if (raced != null) {
                throw new RecordFailure(409, "ALREADY_COMPLETED");
            }
            throw new RecordFailure(409, "INVALID_WORLDCUP_REQUEST");
        }
        return buildView(memberId, today, monday, season);
    }

    static List<MatchPick> validateBracket(WorldcupCatalog.Season season, CompleteRequest request) {
        if (request.matches() == null || request.matches().size() != TOTAL_MATCHES
                || request.winnerCode() == null || request.runnerUpCode() == null) {
            throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
        }
        Set<String> validCodes = new HashSet<>();
        for (WorldcupCatalog.Contender c : season.contenders()) {
            validCodes.add(c.code());
        }

        Map<Integer, List<MatchPick>> byRound = new LinkedHashMap<>();
        byRound.put(16, new ArrayList<>());
        byRound.put(8, new ArrayList<>());
        byRound.put(4, new ArrayList<>());
        byRound.put(2, new ArrayList<>());

        List<MatchPick> normalized = new ArrayList<>(TOTAL_MATCHES);
        for (MatchPick raw : request.matches()) {
            if (raw == null || raw.roundSize() == null || !byRound.containsKey(raw.roundSize())
                    || raw.winnerCode() == null || raw.loserCode() == null) {
                throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
            }
            String w = raw.winnerCode().trim();
            String l = raw.loserCode().trim();
            if (!validCodes.contains(w) || !validCodes.contains(l) || w.equals(l)) {
                throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
            }
            MatchPick clean = new MatchPick(raw.roundSize(), w, l);
            byRound.get(raw.roundSize()).add(clean);
            normalized.add(clean);
        }

        // Verify exact mathematical tournament progression: 16 -> 8 -> 4 -> 2 -> 1
        Set<String> expectedPool = validCodes;
        for (int round : new int[] {16, 8, 4, 2}) {
            List<MatchPick> roundMatches = byRound.get(round);
            if (roundMatches.size() != round / 2) {
                throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
            }
            Set<String> seenInRound = new HashSet<>();
            Set<String> winners = new HashSet<>();
            for (MatchPick m : roundMatches) {
                if (!seenInRound.add(m.winnerCode()) || !seenInRound.add(m.loserCode())) {
                    throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
                }
                winners.add(m.winnerCode());
            }
            if (!seenInRound.equals(expectedPool)) {
                throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
            }
            expectedPool = winners;
        }

        MatchPick finalMatch = byRound.get(2).get(0);
        if (!finalMatch.winnerCode().equals(request.winnerCode().trim())
                || !finalMatch.loserCode().equals(request.runnerUpCode().trim())) {
            throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
        }
        return List.copyOf(normalized);
    }

    private WorldcupView buildView(long memberId, LocalDate today, LocalDate monday, WorldcupCatalog.Season season) {
        String weekKey = catalog.weekKey(monday);
        String currentWeekKey = catalog.weekKey(catalog.mondayOf(today));
        MyResult mine = findMyResult(memberId, weekKey, season.code());
        SeasonStats stats = computeStats(weekKey, season);

        return new WorldcupView(
                weekKey,
                currentWeekKey,
                catalog.weekLabel(monday),
                catalog.weekRangeLabel(monday),
                catalog.recentWeeks(today),
                season.code(),
                season.workplace(),
                season.workplaceLabel(),
                season.title(),
                season.description(),
                season.contenders(),
                mine,
                stats,
                DISCLAIMER);
    }

    private static long extractGeneratedId(KeyHolder keyHolder) {
        Map<String, Object> keys = keyHolder.getKeys();
        if (keys != null && !keys.isEmpty()) {
            for (var entry : keys.entrySet()) {
                if ("id".equalsIgnoreCase(entry.getKey()) && entry.getValue() instanceof Number num) {
                    return num.longValue();
                }
            }
            if (keys.size() == 1 && keys.values().iterator().next() instanceof Number num) {
                return num.longValue();
            }
        }
        Number key = keyHolder.getKey();
        if (key != null) {
            return key.longValue();
        }
        throw new IllegalStateException("Failed to retrieve worldcup_entry key");
    }

    private MyResult findMyResult(long memberId, String weekKey, String seasonCode) {
        return jdbc.query("""
                SELECT winner_code, runner_up_code
                  FROM worldcup_entry
                 WHERE season_week = ? AND season_code = ? AND member_id = ?
                """, (rs, n) -> new MyResult(rs.getString("winner_code"), rs.getString("runner_up_code")),
                weekKey, seasonCode, memberId).stream().findFirst().orElse(null);
    }

    private SeasonStats computeStats(String weekKey, WorldcupCatalog.Season season) {
        Map<String, Long> championCounts = new LinkedHashMap<>();
        Map<String, Long> matchWins = new LinkedHashMap<>();
        Map<String, Long> matchLosses = new LinkedHashMap<>();
        for (WorldcupCatalog.Contender c : season.contenders()) {
            championCounts.put(c.code(), 0L);
            matchWins.put(c.code(), 0L);
            matchLosses.put(c.code(), 0L);
        }

        jdbc.query("""
                SELECT winner_code, COUNT(*) AS cnt
                  FROM worldcup_entry
                 WHERE season_week = ? AND season_code = ?
                 GROUP BY winner_code
                """, rs -> {
            String code = rs.getString("winner_code");
            if (championCounts.containsKey(code)) {
                championCounts.put(code, rs.getLong("cnt"));
            }
        }, weekKey, season.code());

        jdbc.query("""
                SELECT winner_code, COUNT(*) AS cnt
                  FROM worldcup_match_pick
                 WHERE season_week = ? AND season_code = ?
                 GROUP BY winner_code
                """, rs -> {
            String code = rs.getString("winner_code");
            if (matchWins.containsKey(code)) {
                matchWins.put(code, rs.getLong("cnt"));
            }
        }, weekKey, season.code());

        jdbc.query("""
                SELECT loser_code, COUNT(*) AS cnt
                  FROM worldcup_match_pick
                 WHERE season_week = ? AND season_code = ?
                 GROUP BY loser_code
                """, rs -> {
            String code = rs.getString("loser_code");
            if (matchLosses.containsKey(code)) {
                matchLosses.put(code, rs.getLong("cnt"));
            }
        }, weekKey, season.code());

        long totalParticipants = championCounts.values().stream().mapToLong(Long::longValue).sum();
        Map<String, Integer> champPercents = largestRemainderPercents(championCounts, totalParticipants);

        List<ContenderRank> ranking = new ArrayList<>(season.contenders().size());
        for (WorldcupCatalog.Contender c : season.contenders()) {
            long champs = championCounts.getOrDefault(c.code(), 0L);
            long wins = matchWins.getOrDefault(c.code(), 0L);
            long losses = matchLosses.getOrDefault(c.code(), 0L);
            long totalMatches = wins + losses;
            int winRate = totalMatches == 0 ? 0 : (int) Math.round(wins * 100.0 / totalMatches);
            ranking.add(new ContenderRank(
                    c.code(), c.title(), c.behaviorType(), c.ruleId(),
                    champs, champPercents.getOrDefault(c.code(), 0),
                    wins, losses, winRate));
        }
        ranking.sort(Comparator.comparingLong(ContenderRank::championCount).reversed()
                .thenComparingInt(ContenderRank::winRatePercent).reversed()
                .thenComparingLong(ContenderRank::matchWins).reversed()
                .thenComparing(ContenderRank::code));

        return new SeasonStats(totalParticipants, List.copyOf(ranking));
    }

    static Map<String, Integer> largestRemainderPercents(Map<String, Long> counts, long total) {
        Map<String, Integer> percents = new LinkedHashMap<>();
        List<String> keys = new ArrayList<>(counts.keySet());
        if (total <= 0) {
            for (String key : keys) percents.put(key, 0);
            return percents;
        }
        record Share(String key, double remainder, int order) {}
        List<Share> shares = new ArrayList<>(keys.size());
        int sum = 0;
        for (int i = 0; i < keys.size(); i++) {
            String key = keys.get(i);
            double exact = counts.getOrDefault(key, 0L) * 100.0 / total;
            int floor = (int) Math.floor(exact);
            sum += floor;
            percents.put(key, floor);
            shares.add(new Share(key, exact - floor, i));
        }
        int remaining = 100 - sum;
        shares.stream()
                .sorted(Comparator.comparingDouble(Share::remainder).reversed().thenComparingInt(Share::order))
                .limit(Math.max(0, remaining))
                .forEach(s -> percents.put(s.key(), percents.get(s.key()) + 1));
        return percents;
    }

    public record MatchPick(Integer roundSize, String winnerCode, String loserCode) {}

    public record CompleteRequest(String seasonWeek, String seasonCode, String winnerCode,
                                  String runnerUpCode, List<MatchPick> matches) {}

    public record MyResult(String winnerCode, String runnerUpCode) {}

    public record ContenderRank(String code, String title, String behaviorType, String ruleId,
                                long championCount, int championPercent,
                                long matchWins, long matchLosses, int winRatePercent) {}

    public record SeasonStats(long totalParticipants, List<ContenderRank> ranking) {}

    public record WorldcupView(String seasonWeek, String currentWeek, String weekLabel, String weekRangeLabel,
                               List<WorldcupCatalog.WeekOption> availableWeeks,
                               String seasonCode, String workplace, String workplaceLabel,
                               String title, String description,
                               List<WorldcupCatalog.Contender> contenders,
                               MyResult myResult, SeasonStats stats, String disclaimer) {}
}
