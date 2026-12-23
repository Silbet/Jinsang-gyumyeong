package com.jinsang.dex;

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
class BehaviorDexCatalog {
    static final int EXPECTED_TOTAL = 42;
    static final List<CategoryMeta> CATEGORIES = List.of(
            new CategoryMeta("A", "보상·특혜 압박", 8),
            new CategoryMeta("B", "폭언·모욕", 8),
            new CategoryMeta("C", "반복 요구·운영 방해", 8),
            new CategoryMeta("D", "수칙 위반·타인 방해", 8),
            new CategoryMeta("E", "강요·사생활·권한 경계", 6),
            new CategoryMeta("F", "안전 경보 · 심각 위험", 4));
    private static final Set<String> SEVERITY_LEVELS = Set.of("CAUTION", "CAUTION_TO_SEVERE", "SEVERE");
    private static final Set<String> ICON_KEYS = Set.of(
            "sprite", "scale", "eye-off", "ban", "user-x", "hammer",
            "shield-stop", "shield-alert", "shield-ban", "shield-off", "shield-lock");

    private final List<BehaviorEntry> entries;
    private final Map<String, BehaviorEntry> byCode;

    BehaviorDexCatalog(ObjectMapper json) {
        List<BehaviorEntry> loaded = loadAndValidate(json);
        this.entries = loaded;
        Map<String, BehaviorEntry> map = new LinkedHashMap<>();
        for (BehaviorEntry e : loaded) {
            map.put(e.code(), e);
        }
        this.byCode = Map.copyOf(map);
    }

    List<BehaviorEntry> all() {
        return entries;
    }

    Optional<BehaviorEntry> findByCode(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(byCode.get(code.trim().toUpperCase()));
    }

    private static List<BehaviorEntry> loadAndValidate(ObjectMapper json) {
        ClassPathResource resource = new ClassPathResource("dex/behaviors-v2.json");
        List<BehaviorEntry> loaded;
        try (InputStream in = resource.getInputStream()) {
            loaded = json.readValue(in, new TypeReference<>() {});
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load dex/behaviors-v2.json", ex);
        }
        if (loaded == null || loaded.size() != EXPECTED_TOTAL) {
            throw new IllegalStateException("dex/behaviors-v2.json must contain exactly " + EXPECTED_TOTAL + " entries");
        }
        Map<String, CategoryMeta> categoryByCode = new LinkedHashMap<>();
        for (CategoryMeta meta : CATEGORIES) {
            categoryByCode.put(meta.code(), meta);
        }
        Map<String, Integer> perCategory = new LinkedHashMap<>();
        Map<String, BehaviorEntry> seen = new LinkedHashMap<>();
        for (BehaviorEntry entry : loaded) {
            if (entry.code() == null || !entry.code().matches("^[A-F]0[1-8]$") || seen.containsKey(entry.code())) {
                throw new IllegalStateException("Invalid or duplicate dex code: " + entry.code());
            }
            CategoryMeta meta = categoryByCode.get(entry.categoryCode());
            if (meta == null
                    || !entry.code().startsWith(entry.categoryCode())
                    || !meta.label().equals(entry.category())
                    || blank(entry.name()) || blank(entry.tagline())
                    || blank(entry.appliesTo()) || blank(entry.ruleBasis())) {
                throw new IllegalStateException("Incomplete dex metadata: " + entry.code());
            }
            if (!SEVERITY_LEVELS.contains(entry.severityLevel()) || !ICON_KEYS.contains(entry.iconKey())) {
                throw new IllegalStateException("Invalid severity or iconKey in dex entry: " + entry.code());
            }
            if ("SEVERE".equals(entry.severityLevel()) && (!entry.safetyAlert() || "sprite".equals(entry.iconKey()))) {
                throw new IllegalStateException("SEVERE dex entry must use safetyAlert without playful sprite: "
                        + entry.code());
            }
            if ("F".equals(entry.categoryCode()) && !entry.safetyAlert()) {
                throw new IllegalStateException("Category F dex entry must set safetyAlert=true: " + entry.code());
            }
            if (entry.ruleIds() == null || entry.ruleIds().isEmpty()
                    || entry.ruleIds().stream().anyMatch(BehaviorDexCatalog::blank)) {
                throw new IllegalStateException("Missing ruleIds in dex entry: " + entry.code());
            }
            if (entry.traits() == null || entry.traits().size() < 2
                    || entry.traits().stream().anyMatch(BehaviorDexCatalog::blank)) {
                throw new IllegalStateException("Invalid traits in dex entry: " + entry.code());
            }
            if (entry.trickyCase() == null
                    || blank(entry.trickyCase().context())
                    || blank(entry.trickyCase().legitimateExample())
                    || blank(entry.trickyCase().problemExample())
                    || blank(entry.trickyCase().distinction())) {
                throw new IllegalStateException("Invalid trickyCase in dex entry: " + entry.code());
            }
            if (entry.responseGuide() == null
                    || blank(entry.responseGuide().principle())
                    || blank(entry.responseGuide().samplePhrase())) {
                throw new IllegalStateException("Invalid responseGuide in dex entry: " + entry.code());
            }
            if (entry.quiz() == null
                    || blank(entry.quiz().question())
                    || entry.quiz().options() == null || entry.quiz().options().size() != 3
                    || entry.quiz().options().stream().anyMatch(BehaviorDexCatalog::blank)
                    || entry.quiz().correctIndex() < 0 || entry.quiz().correctIndex() >= 3
                    || blank(entry.quiz().explanation())) {
                throw new IllegalStateException("Invalid quiz in dex entry: " + entry.code());
            }
            seen.put(entry.code(), entry);
            perCategory.merge(entry.categoryCode(), 1, Integer::sum);
        }
        for (CategoryMeta meta : CATEGORIES) {
            if (perCategory.getOrDefault(meta.code(), 0) != meta.expectedCount()) {
                throw new IllegalStateException("Dex category " + meta.code()
                        + " must contain " + meta.expectedCount() + " entries");
            }
        }
        return List.copyOf(loaded);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    public record CategoryMeta(String code, String label, int expectedCount) {}

    public record TrickyCase(String context, String legitimateExample, String problemExample, String distinction) {}

    public record ResponseGuide(String principle, String samplePhrase) {}

    public record Quiz(String question, List<String> options, int correctIndex, String explanation) {}

    public record BehaviorEntry(String code, String categoryCode, String category, String secondaryCategory,
                                String name, String tagline, String severityLevel, boolean safetyAlert,
                                String iconKey, List<String> ruleIds, String appliesTo, String ruleBasis,
                                List<String> traits, TrickyCase trickyCase, ResponseGuide responseGuide, Quiz quiz) {}
}
