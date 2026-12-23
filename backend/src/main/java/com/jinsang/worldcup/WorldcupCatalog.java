package com.jinsang.worldcup;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.recording.RecordFailure;
import java.io.IOException;
import java.io.InputStream;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
class WorldcupCatalog {
    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final int CONTENDERS_PER_SEASON = 16;
    static final int RECENT_WEEK_WINDOW = 4;
    private static final LocalDate EPOCH_MONDAY = LocalDate.of(2026, 1, 5);
    private static final Pattern WEEK_PATTERN = Pattern.compile("^(\\d{4})-W(\\d{2})$");

    private final List<Season> seasons;

    WorldcupCatalog(ObjectMapper json) {
        this.seasons = loadAndValidate(json);
    }

    List<Season> allSeasons() {
        return seasons;
    }

    LocalDate mondayOf(LocalDate date) {
        return date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    String weekKey(LocalDate monday) {
        int weekYear = monday.get(IsoFields.WEEK_BASED_YEAR);
        int week = monday.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        return String.format("%04d-W%02d", weekYear, week);
    }

    String weekLabel(LocalDate monday) {
        int weekYear = monday.get(IsoFields.WEEK_BASED_YEAR);
        int week = monday.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
        return weekYear + "년 " + week + "주차";
    }

    String weekRangeLabel(LocalDate monday) {
        LocalDate sunday = monday.plusDays(6);
        return String.format("%02d.%02d(월) ~ %02d.%02d(일)",
                monday.getMonthValue(), monday.getDayOfMonth(),
                sunday.getMonthValue(), sunday.getDayOfMonth());
    }

    List<WeekOption> recentWeeks(LocalDate today) {
        LocalDate currentMonday = mondayOf(today);
        List<WeekOption> options = new ArrayList<>(RECENT_WEEK_WINDOW);
        for (int i = 0; i < RECENT_WEEK_WINDOW; i++) {
            LocalDate monday = currentMonday.minusWeeks(i);
            Season season = seasonForMonday(monday);
            options.add(new WeekOption(
                    weekKey(monday),
                    i == 0 ? "이번 주 · " + season.workplaceLabel() : weekLabel(monday) + " · " + season.workplaceLabel(),
                    weekRangeLabel(monday),
                    season.code(),
                    season.workplaceLabel(),
                    i == 0));
        }
        return List.copyOf(options);
    }

    LocalDate resolveWeekMonday(String rawWeek, LocalDate today) {
        LocalDate currentMonday = mondayOf(today);
        if (rawWeek == null || rawWeek.isBlank()) {
            return currentMonday;
        }
        Matcher matcher = WEEK_PATTERN.matcher(rawWeek.trim());
        if (!matcher.matches()) {
            throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
        }
        int weekYear = Integer.parseInt(matcher.group(1));
        int week = Integer.parseInt(matcher.group(2));
        LocalDate targetMonday;
        try {
            targetMonday = LocalDate.of(weekYear, 1, 4)
                    .with(IsoFields.WEEK_OF_WEEK_BASED_YEAR, week)
                    .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        } catch (RuntimeException ex) {
            throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
        }
        if (!weekKey(targetMonday).equals(rawWeek.trim())) {
            throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
        }
        LocalDate earliest = currentMonday.minusWeeks(RECENT_WEEK_WINDOW - 1L);
        if (targetMonday.isAfter(currentMonday) || targetMonday.isBefore(earliest)) {
            throw new RecordFailure(400, "INVALID_WORLDCUP_REQUEST");
        }
        return targetMonday;
    }

    Season seasonForMonday(LocalDate monday) {
        long weeks = ChronoUnit.WEEKS.between(EPOCH_MONDAY, monday);
        int idx = Math.floorMod(weeks, seasons.size());
        return seasons.get(idx);
    }

    private static List<Season> loadAndValidate(ObjectMapper json) {
        ClassPathResource resource = new ClassPathResource("worldcup/seasons-v1.json");
        List<Season> loaded;
        try (InputStream in = resource.getInputStream()) {
            loaded = json.readValue(in, new TypeReference<>() {});
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load worldcup/seasons-v1.json", ex);
        }
        if (loaded == null || loaded.size() < 4) {
            throw new IllegalStateException("worldcup/seasons-v1.json must contain at least 4 seasons");
        }
        Map<String, Season> seenSeasons = new LinkedHashMap<>();
        for (Season s : loaded) {
            if (blank(s.code()) || seenSeasons.containsKey(s.code())
                    || blank(s.workplace()) || blank(s.workplaceLabel())
                    || blank(s.title()) || blank(s.description())) {
                throw new IllegalStateException("Invalid or duplicate worldcup season: " + s.code());
            }
            if (s.contenders() == null || s.contenders().size() != CONTENDERS_PER_SEASON) {
                throw new IllegalStateException("Season " + s.code() + " must contain exactly 16 contenders");
            }
            Map<String, Contender> seenContenders = new LinkedHashMap<>();
            for (Contender c : s.contenders()) {
                if (blank(c.code()) || seenContenders.containsKey(c.code())
                        || blank(c.title()) || blank(c.quote()) || blank(c.context())
                        || blank(c.behaviorType()) || blank(c.ruleId()) || blank(c.quickTip())) {
                    throw new IllegalStateException("Invalid contender in season " + s.code() + ": " + c.code());
                }
                seenContenders.put(c.code(), c);
            }
            seenSeasons.put(s.code(), s);
        }
        return List.copyOf(loaded);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    public record Contender(String code, String title, String quote, String context,
                            String behaviorType, String ruleId, String quickTip) {}

    public record Season(String code, String workplace, String workplaceLabel,
                         String title, String description, List<Contender> contenders) {}

    public record WeekOption(String seasonWeek, String label, String rangeLabel,
                             String seasonCode, String workplaceLabel, boolean current) {}
}
