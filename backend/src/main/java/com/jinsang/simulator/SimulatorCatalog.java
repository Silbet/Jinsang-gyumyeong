package com.jinsang.simulator;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
class SimulatorCatalog {
    static final int EXPECTED_TOTAL = 16;
    static final List<OptionMeta> WORKPLACES = List.of(
            new OptionMeta("CAFE", "카페"),
            new OptionMeta("CONVENIENCE", "편의점"),
            new OptionMeta("RESTAURANT", "음식점"),
            new OptionMeta("CALL_CENTER", "콜센터"),
            new OptionMeta("RETAIL", "의류·매장"),
            new OptionMeta("HOSPITAL", "병원·약국"),
            new OptionMeta("SALON", "미용·뷰티"),
            new OptionMeta("HOTEL", "호텔·숙박"));
    static final List<OptionMeta> DIFFICULTIES = List.of(
            new OptionMeta("EASY", "입문"),
            new OptionMeta("NORMAL", "보통"),
            new OptionMeta("HARD", "도전"));
    private static final Set<String> WORKPLACE_CODES = Set.of(
            "CAFE", "CONVENIENCE", "RESTAURANT", "CALL_CENTER",
            "RETAIL", "HOSPITAL", "SALON", "HOTEL");
    private static final Set<String> DIFFICULTY_CODES = Set.of("EASY", "NORMAL", "HARD");

    private final List<Scenario> scenarios;
    private final Map<String, Scenario> byCode;

    SimulatorCatalog(ObjectMapper json) {
        List<Scenario> loaded = loadAndValidate(json);
        this.scenarios = loaded;
        Map<String, Scenario> map = new LinkedHashMap<>();
        for (Scenario s : loaded) {
            map.put(s.code(), s);
        }
        this.byCode = Map.copyOf(map);
    }

    List<Scenario> all() {
        return scenarios;
    }

    Optional<Scenario> findByCode(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(byCode.get(code.trim().toUpperCase()));
    }

    private static List<Scenario> loadAndValidate(ObjectMapper json) {
        ClassPathResource resource = new ClassPathResource("simulator/scenarios-v1.json");
        List<Scenario> loaded;
        try (InputStream in = resource.getInputStream()) {
            loaded = json.readValue(in, new TypeReference<>() {});
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load simulator/scenarios-v1.json", ex);
        }
        if (loaded == null || loaded.size() != EXPECTED_TOTAL) {
            throw new IllegalStateException("simulator/scenarios-v1.json must contain exactly "
                    + EXPECTED_TOTAL + " scenarios");
        }
        Map<String, Scenario> seen = new LinkedHashMap<>();
        for (Scenario s : loaded) {
            if (blank(s.code()) || !s.code().matches("^SIM-[A-Z]+-0[1-9]$") || seen.containsKey(s.code())) {
                throw new IllegalStateException("Invalid or duplicate simulator scenario code: " + s.code());
            }
            if (!WORKPLACE_CODES.contains(s.workplace()) || blank(s.workplaceLabel())
                    || !DIFFICULTY_CODES.contains(s.difficulty()) || blank(s.difficultyLabel())
                    || blank(s.title()) || blank(s.personaCode()) || !s.personaCode().matches("^[A-D]0[1-8]$")
                    || blank(s.personaName()) || blank(s.summary()) || blank(s.customerPersona())
                    || blank(s.openingLine()) || blank(s.goal())) {
                throw new IllegalStateException("Incomplete simulator scenario metadata: " + s.code());
            }
            if (s.ruleIds() == null || s.ruleIds().isEmpty() || s.ruleIds().stream().anyMatch(SimulatorCatalog::blank)) {
                throw new IllegalStateException("Missing ruleIds in simulator scenario: " + s.code());
            }
            if (s.maxTurns() < 3 || s.maxTurns() > 6 || s.initialTension() < 30 || s.initialTension() > 95) {
                throw new IllegalStateException("Invalid turns or tension range in simulator scenario: " + s.code());
            }
            if (s.initialSuggestions() == null || s.initialSuggestions().size() != 3
                    || s.initialSuggestions().stream().anyMatch(SimulatorCatalog::blank)
                    || s.followUpSuggestions() == null || s.followUpSuggestions().size() != 3
                    || s.followUpSuggestions().stream().anyMatch(SimulatorCatalog::blank)) {
                throw new IllegalStateException("Simulator scenario must define 3 initial and 3 follow-up suggestions: "
                        + s.code());
            }
            if (s.ruleBranches() == null
                    || s.ruleBranches().calmed() == null || s.ruleBranches().calmed().isEmpty()
                    || s.ruleBranches().persistent() == null || s.ruleBranches().persistent().isEmpty()
                    || s.ruleBranches().escalated() == null || s.ruleBranches().escalated().isEmpty()
                    || blank(s.ruleBranches().resolved())) {
                throw new IllegalStateException("Invalid ruleBranches in simulator scenario: " + s.code());
            }
            seen.put(s.code(), s);
        }
        return List.copyOf(loaded);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    public record OptionMeta(String code, String label) {}

    public record RuleBranches(List<String> calmed, List<String> persistent, List<String> escalated, String resolved) {}

    public record Scenario(String code, String workplace, String workplaceLabel,
                           String difficulty, String difficultyLabel,
                           String title, String personaCode, String personaName,
                           String summary, String customerPersona,
                           String openingLine, String goal, List<String> ruleIds,
                           int maxTurns, int initialTension, boolean safetyScenario,
                           List<String> initialSuggestions, RuleBranches ruleBranches,
                           List<String> followUpSuggestions) {}
}
