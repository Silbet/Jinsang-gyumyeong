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
    static final int EXPECTED_TOTAL = 32;
    static final List<CategoryMeta> CATEGORIES = List.of(
            new CategoryMeta("A", "보상·특혜 압박"),
            new CategoryMeta("B", "폭언·모욕"),
            new CategoryMeta("C", "반복 요구·운영 방해"),
            new CategoryMeta("D", "수칙 위반·타인 방해"));
    private static final Set<String> CATEGORY_CODES = Set.of("A", "B", "C", "D");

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
            throw new IllegalStateException("dex/behaviors-v2.json must contain exactly 32 entries");
        }
        Map<String, Integer> perCategory = new LinkedHashMap<>();
        Map<String, BehaviorEntry> seen = new LinkedHashMap<>();
        for (BehaviorEntry entry : loaded) {
            if (entry.code() == null || !entry.code().matches("^[A-D]0[1-8]$") || seen.containsKey(entry.code())) {
                throw new IllegalStateException("Invalid or duplicate dex code: " + entry.code());
            }
            if (!CATEGORY_CODES.contains(entry.categoryCode())
                    || !entry.code().startsWith(entry.categoryCode())
                    || blank(entry.category()) || blank(entry.name()) || blank(entry.tagline())) {
                throw new IllegalStateException("Incomplete dex metadata: " + entry.code());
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
        for (String cat : CATEGORY_CODES) {
            if (perCategory.getOrDefault(cat, 0) != 8) {
                throw new IllegalStateException("Each dex category must contain 8 entries: " + cat);
            }
        }
        return List.copyOf(loaded);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    public record CategoryMeta(String code, String label) {}

    public record TrickyCase(String context, String legitimateExample, String problemExample, String distinction) {}

    public record ResponseGuide(String principle, String samplePhrase) {}

    public record Quiz(String question, List<String> options, int correctIndex, String explanation) {}

    public record BehaviorEntry(String code, String categoryCode, String category, String name, String tagline,
                                List<String> traits, TrickyCase trickyCase, ResponseGuide responseGuide, Quiz quiz) {}
}
