package com.jinsang.daily;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.recording.RecordFailure;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
class DailyCaseCatalog {
    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final int WINDOW_DAYS = 7;
    private static final LocalDate ROTATION_EPOCH = LocalDate.of(2026, 12, 23);
    private static final Set<String> ALLOWED_VERDICTS = Set.of("CUSTOMER", "EMPLOYEE", "BOTH", "NEITHER");
    private static final Set<String> ALLOWED_LEVELS = Set.of("NONE", "MILD", "CAUTION", "SEVERE");
    private static final Set<String> ALLOWED_SPEAKERS = Set.of("CUSTOMER", "EMPLOYEE");

    private final List<DailyCaseEntry> entries;

    DailyCaseCatalog(ObjectMapper json) {
        this.entries = loadAndValidate(json);
    }

    DailyCaseEntry caseFor(LocalDate date) {
        long days = ChronoUnit.DAYS.between(ROTATION_EPOCH, date);
        int index = Math.floorMod(days, entries.size());
        return entries.get(index);
    }

    List<LocalDate> recentDates(LocalDate today) {
        List<LocalDate> dates = new ArrayList<>(WINDOW_DAYS);
        for (int i = 0; i < WINDOW_DAYS; i++) {
            dates.add(today.minusDays(i));
        }
        return List.copyOf(dates);
    }

    LocalDate resolveDate(String rawDate, LocalDate today) {
        if (rawDate == null || rawDate.isBlank()) {
            return today;
        }
        LocalDate parsed;
        try {
            parsed = LocalDate.parse(rawDate.trim());
        } catch (Exception ex) {
            throw new RecordFailure(400, "INVALID_CASE_DATE");
        }
        LocalDate earliest = today.minusDays(WINDOW_DAYS - 1L);
        if (parsed.isAfter(today) || parsed.isBefore(earliest)) {
            throw new RecordFailure(400, "INVALID_CASE_DATE");
        }
        return parsed;
    }

    int size() {
        return entries.size();
    }

    private static List<DailyCaseEntry> loadAndValidate(ObjectMapper json) {
        ClassPathResource resource = new ClassPathResource("daily/cases-v1.json");
        List<DailyCaseEntry> loaded;
        try (InputStream in = resource.getInputStream()) {
            loaded = json.readValue(in, new TypeReference<>() {});
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load daily/cases-v1.json", ex);
        }
        if (loaded == null || loaded.isEmpty()) {
            throw new IllegalStateException("daily/cases-v1.json must contain at least one case");
        }
        Set<String> codes = new HashSet<>();
        for (DailyCaseEntry entry : loaded) {
            if (entry.code() == null || entry.code().isBlank() || !codes.add(entry.code())) {
                throw new IllegalStateException("Duplicate or blank daily case code: " + entry.code());
            }
            if (entry.category() == null || entry.category().isBlank()
                    || entry.title() == null || entry.title().isBlank()
                    || entry.initialScenario() == null || entry.initialScenario().isBlank()
                    || entry.initialDialogue() == null || entry.initialDialogue().isEmpty()
                    || entry.extraContext() == null || entry.extraContext().summary() == null
                    || entry.extraContext().summary().isBlank()
                    || entry.extraContext().dialogue() == null || entry.extraContext().dialogue().isEmpty()) {
                throw new IllegalStateException("Incomplete daily case entry: " + entry.code());
            }
            validateDialogue(entry.code(), entry.initialDialogue());
            validateDialogue(entry.code(), entry.extraContext().dialogue());
            validateJudgment(entry.code(), entry.stage1Judgment(), false);
            validateJudgment(entry.code(), entry.stage2Judgment(), true);
        }
        return List.copyOf(loaded);
    }

    private static void validateDialogue(String code, List<DialogueLine> lines) {
        for (DialogueLine line : lines) {
            if (!ALLOWED_SPEAKERS.contains(line.speaker()) || line.text() == null || line.text().isBlank()) {
                throw new IllegalStateException("Invalid dialogue line in case " + code);
            }
        }
    }

    private static void validateJudgment(String code, StageJudgment judgment, boolean requireChangeNote) {
        if (judgment == null
                || !ALLOWED_VERDICTS.contains(judgment.verdict())
                || !ALLOWED_LEVELS.contains(judgment.employeeLevel())
                || !ALLOWED_LEVELS.contains(judgment.customerLevel())
                || judgment.summary() == null || judgment.summary().isBlank()
                || judgment.reasons() == null || judgment.reasons().isEmpty()) {
            throw new IllegalStateException("Invalid judgment in case " + code);
        }
        if (requireChangeNote && (judgment.changeNote() == null || judgment.changeNote().isBlank())) {
            throw new IllegalStateException("Missing stage 2 changeNote in case " + code);
        }
    }

    public record DialogueLine(String speaker, String text) {}

    public record ExtraContext(String summary, List<DialogueLine> dialogue) {}

    public record StageJudgment(String verdict, String employeeLevel, String customerLevel,
                                String summary, String changeNote, List<String> reasons, List<String> ruleRefs) {}

    public record DailyCaseEntry(String code, String category, String title, String initialScenario,
                                 List<DialogueLine> initialDialogue, StageJudgment stage1Judgment,
                                 ExtraContext extraContext, StageJudgment stage2Judgment) {}
}
