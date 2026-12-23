package com.jinsang.dex;

import com.jinsang.recording.RecordFailure;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class BehaviorDexService {
    private static final String DISCLAIMER =
            "진상 도감은 특정 사람을 낙인찍기 위한 분류가 아니라, 판단기준(rules-v1) 8개 행동 유형의 경계와 안전한 대응법을 고객·직원 동일 기준으로 익히는 학습 도감이에요.";

    private final JdbcTemplate jdbc;
    private final BehaviorDexCatalog catalog;

    BehaviorDexService(JdbcTemplate jdbc, BehaviorDexCatalog catalog) {
        this.jdbc = jdbc;
        this.catalog = catalog;
    }

    DexView readDex(long memberId) {
        Map<String, Instant> unlocked = unlockedCodes(memberId);
        Map<String, Integer> unlockedPerCategory = new LinkedHashMap<>();
        Map<String, Integer> totalPerCategory = new LinkedHashMap<>();
        for (BehaviorDexCatalog.CategoryMeta meta : BehaviorDexCatalog.CATEGORIES) {
            unlockedPerCategory.put(meta.code(), 0);
            totalPerCategory.put(meta.code(), 0);
        }

        List<DexEntryView> items = new ArrayList<>(catalog.all().size());
        int unlockedCount = 0;
        for (BehaviorDexCatalog.BehaviorEntry entry : catalog.all()) {
            totalPerCategory.merge(entry.categoryCode(), 1, Integer::sum);
            Instant unlockedAt = unlocked.get(entry.code());
            boolean isUnlocked = unlockedAt != null;
            if (isUnlocked) {
                unlockedCount++;
                unlockedPerCategory.merge(entry.categoryCode(), 1, Integer::sum);
            }
            // Spoiler-free: keep detailed basis, traits, tricky case, and guide sealed until unlocked via quiz.
            items.add(new DexEntryView(
                    entry.code(),
                    entry.categoryCode(),
                    entry.category(),
                    entry.secondaryCategory(),
                    entry.name(),
                    entry.tagline(),
                    entry.severityLevel(),
                    entry.safetyAlert(),
                    entry.iconKey(),
                    entry.ruleIds(),
                    entry.appliesTo(),
                    isUnlocked,
                    unlockedAt,
                    isUnlocked ? entry.ruleBasis() : null,
                    isUnlocked ? entry.traits() : null,
                    isUnlocked ? entry.trickyCase() : null,
                    isUnlocked ? entry.responseGuide() : null,
                    entry.quiz().question(),
                    entry.quiz().options(),
                    isUnlocked ? entry.quiz().explanation() : null));
        }

        int totalCount = catalog.all().size();
        int completionPercent = percent(unlockedCount, totalCount);

        List<CategoryProgress> categories = BehaviorDexCatalog.CATEGORIES.stream()
                .map(meta -> {
                    int count = unlockedPerCategory.getOrDefault(meta.code(), 0);
                    int catTotal = totalPerCategory.getOrDefault(meta.code(), meta.expectedCount());
                    return new CategoryProgress(meta.code(), meta.label(), count, catTotal, percent(count, catTotal));
                })
                .toList();

        return new DexView(unlockedCount, totalCount, completionPercent, categories, List.copyOf(items), DISCLAIMER);
    }

    QuizSubmitResponse submitQuiz(long memberId, String rawCode, QuizSubmitRequest request) {
        BehaviorDexCatalog.BehaviorEntry entry = catalog.findByCode(rawCode)
                .orElseThrow(() -> new RecordFailure(400, "INVALID_DEX_REQUEST"));
        if (request == null || request.selectedIndex() == null
                || request.selectedIndex() < 0 || request.selectedIndex() >= entry.quiz().options().size()) {
            throw new RecordFailure(400, "INVALID_DEX_REQUEST");
        }

        boolean alreadyUnlocked = unlockedCodes(memberId).containsKey(entry.code());
        if (request.selectedIndex() != entry.quiz().correctIndex()) {
            return new QuizSubmitResponse(
                    entry.code(),
                    false,
                    false,
                    alreadyUnlocked,
                    "보기에서 실제로 확인된 행동과 그 전후 상황을 다시 살펴보세요.",
                    null,
                    null);
        }

        boolean newlyUnlocked = false;
        if (!alreadyUnlocked) {
            try {
                jdbc.update("""
                        INSERT INTO behavior_dex_unlock (member_id, behavior_code, unlocked_via)
                        VALUES (?, ?, 'QUIZ')
                        """, memberId, entry.code());
                newlyUnlocked = true;
            } catch (DataIntegrityViolationException ex) {
                // Concurrent duplicate quiz submission for same member & code is idempotent.
                if (!unlockedCodes(memberId).containsKey(entry.code())) {
                    throw new RecordFailure(409, "INVALID_DEX_REQUEST");
                }
            }
        }
        return new QuizSubmitResponse(
                entry.code(),
                true,
                newlyUnlocked,
                true,
                null,
                entry.quiz().explanation(),
                readDex(memberId));
    }

    private Map<String, Instant> unlockedCodes(long memberId) {
        Map<String, Instant> result = new LinkedHashMap<>();
        jdbc.query("""
                SELECT behavior_code, unlocked_at
                  FROM behavior_dex_unlock
                 WHERE member_id = ?
                """, rows -> {
            String code = rows.getString("behavior_code");
            LocalDateTime ts = rows.getObject("unlocked_at", LocalDateTime.class);
            result.put(code, ts == null ? Instant.EPOCH : ts.toInstant(ZoneOffset.UTC));
        }, memberId);
        return result;
    }

    private static int percent(int part, int total) {
        if (total <= 0) return 0;
        return (int) Math.round(part * 100.0 / total);
    }

    public record QuizSubmitRequest(Integer selectedIndex) {}

    public record CategoryProgress(String code, String label, int unlockedCount, int totalCount, int completionPercent) {}

    public record DexEntryView(String code, String categoryCode, String category, String secondaryCategory,
                               String name, String tagline, String severityLevel, boolean safetyAlert,
                               String iconKey, List<String> ruleIds, String appliesTo,
                               boolean unlocked, Instant unlockedAt, String ruleBasis,
                               List<String> traits,
                               BehaviorDexCatalog.TrickyCase trickyCase,
                               BehaviorDexCatalog.ResponseGuide responseGuide,
                               String quizQuestion, List<String> quizOptions, String quizExplanation) {}

    public record DexView(int unlockedCount, int totalCount, int completionPercent,
                          List<CategoryProgress> categories, List<DexEntryView> items, String disclaimer) {}

    public record QuizSubmitResponse(String code, boolean correct, boolean newlyUnlocked, boolean unlocked,
                                     String hint, String explanation, DexView dex) {}
}
