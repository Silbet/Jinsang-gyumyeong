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
            "진상 도감은 특정 사람을 낙인찍기 위한 분류가 아니라, 갈등을 키우는 문제 행동 패턴을 알아보고 안전하게 대응하기 위한 학습 도감이에요.";

    private final JdbcTemplate jdbc;
    private final BehaviorDexCatalog catalog;

    BehaviorDexService(JdbcTemplate jdbc, BehaviorDexCatalog catalog) {
        this.jdbc = jdbc;
        this.catalog = catalog;
    }

    DexView readDex(long memberId) {
        Map<String, Instant> unlocked = unlockedCodes(memberId);
        Map<String, Integer> unlockedPerCategory = new LinkedHashMap<>();
        for (BehaviorDexCatalog.CategoryMeta meta : BehaviorDexCatalog.CATEGORIES) {
            unlockedPerCategory.put(meta.code(), 0);
        }

        List<DexEntryView> items = new ArrayList<>(catalog.all().size());
        int unlockedCount = 0;
        for (BehaviorDexCatalog.BehaviorEntry entry : catalog.all()) {
            Instant unlockedAt = unlocked.get(entry.code());
            boolean isUnlocked = unlockedAt != null;
            if (isUnlocked) {
                unlockedCount++;
                unlockedPerCategory.merge(entry.categoryCode(), 1, Integer::sum);
            }
            // Spoiler-free: keep detailed guide and tricky case sealed until unlocked via quiz.
            items.add(new DexEntryView(
                    entry.code(),
                    entry.categoryCode(),
                    entry.category(),
                    entry.name(),
                    entry.tagline(),
                    isUnlocked,
                    unlockedAt,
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
                    return new CategoryProgress(meta.code(), meta.label(), count, 8, percent(count, 8));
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
                    entry.trickyCase().distinction(),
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

    public record DexEntryView(String code, String categoryCode, String category, String name, String tagline,
                               boolean unlocked, Instant unlockedAt, List<String> traits,
                               BehaviorDexCatalog.TrickyCase trickyCase,
                               BehaviorDexCatalog.ResponseGuide responseGuide,
                               String quizQuestion, List<String> quizOptions, String quizExplanation) {}

    public record DexView(int unlockedCount, int totalCount, int completionPercent,
                          List<CategoryProgress> categories, List<DexEntryView> items, String disclaimer) {}

    public record QuizSubmitResponse(String code, boolean correct, boolean newlyUnlocked, boolean unlocked,
                                     String hint, String explanation, DexView dex) {}
}
