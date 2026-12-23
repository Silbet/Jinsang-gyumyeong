package com.jinsang.history;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.recording.RecordFailure;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HistorySearchService {
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_TITLE_LENGTH = 44;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern LEADING_META = Pattern.compile(
            "^(?:(?:양측(?:의)?\\s*(?:발언|대화)을\\s*(?:살펴보(?:니|면)|살펴본\\s*결과|기준으로)|"
                    + "이번\\s*대화에서는|대화\\s*내용을\\s*(?:살펴보(?:니|면)|보면)|"
                    + "검토한\\s*대본(?:에서|을\\s*보면)|전체\\s*대화에서)[,\\s]*)");
    private static final Pattern TRAILING_META = Pattern.compile(
            "(?:\\s*(?:주의|경미|심각)\\s*(?:단계|수준)(?:의\\s*행동)?(?:이|으로|로)?\\s*"
                    + "(?:확인됐어요|판단됐어요|해당해요|보였어요|보여요)"
                    + "|\\s*(?:패턴|행동|모습|태도)이\\s*(?:확인됐어요|보였어요|나타났어요|드러났어요)"
                    + "|\\s*(?:으로|로)\\s*판단됐어요"
                    + "|\\s*(?:이|가)?\\s*(?:확인됐어요|판단됐어요|보였어요|있었어요))$");
    private static final Pattern TRAILING_SITUATION_COPULA = Pattern.compile(
            "(상황)(?:이에요|입니다|이었어요|였어요)$");
    private static final Pattern GENERIC_SUMMARY = Pattern.compile(
            "(?:양측\\s*(?:모두|발언)|정상\\s*범위|(?:주의|경미|심각)\\s*(?:단계|수준)|판단됐어요|확인됐어요)");
    private static final Instant MIN_TIME = Instant.parse("1000-01-01T00:00:00Z");
    private static final Instant EXCLUSIVE_MAX_TIME = Instant.parse("+10000-01-01T00:00:00Z");
    private final HistoryReadMapper mapper;

    HistorySearchService(HistoryReadMapper mapper) {
        this.mapper = mapper;
    }

    /** 서버 인증으로 확인한 회원만 받는다. URL, 폼, 커서의 회원 번호로 인증을 대체하지 않는다. */
    @Transactional(readOnly = true)
    public Page search(AuthenticatedOwner owner, Filters filters, Cursor after, int pageSize) {
        Objects.requireNonNull(owner, "Authenticated owner required");
        Objects.requireNonNull(filters, "Search filters required");
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Page size must be 1 to 100");
        }
        if (after != null && (owner.memberId() != after.ownerId || !filters.equals(after.filters))) {
            throw new IllegalArgumentException("Cursor does not match current search");
        }
        List<Item> rows = mapper.search(
                owner.memberId(), utc(filters.savedFromInclusive()), utc(filters.savedUntilExclusive()),
                filters.status(), filters.finalVerdict(), after == null ? null : after.savedAt,
                after == null ? null : after.id, pageSize + 1)
                .stream()
                .map(row -> new Item(
                        row.id(),
                        row.savedAtUtc(),
                        row.status(),
                        row.finalVerdict(),
                        row.hasAudio(),
                        summarizeTitle(row.responseJson(), row.assessmentsJson(),
                                row.resultSummary(), row.reviewedContext(), row.finalVerdict())))
                .toList();
        if (rows.size() <= pageSize) {
            return new Page(rows, null);
        }
        List<Item> visible = rows.subList(0, pageSize);
        Item last = visible.get(visible.size() - 1);
        return new Page(visible, new Cursor(owner.memberId(), filters, last.savedAtUtc(), last.id()));
    }

    public record Recent(List<Item> items, Long nextBefore) {}

    @Transactional(readOnly = true)
    public Recent recent(AuthenticatedOwner owner, Long before) {
        return recent(owner, new Filters(null, null, null, null), before);
    }

    @Transactional(readOnly = true)
    public Recent recent(AuthenticatedOwner owner, Filters filters, Long before) {
        Filters effective = filters == null ? new Filters(null, null, null, null) : filters;
        Cursor after = null;
        if (before != null) {
            LocalDateTime time = mapper.findBoundary(owner.memberId(), before);
            if (time == null) {
                throw new RecordFailure(400, "INVALID_CURSOR");
            }
            after = new Cursor(owner.memberId(), effective, time, before);
        }
        Page page = search(owner, effective, after, 20);
        return new Recent(page.items(), page.nextCursor == null ? null : page.nextCursor.id);
    }

    private static LocalDateTime utc(Instant time) {
        if (time == null) {
            return null;
        }
        if (time.isBefore(MIN_TIME) || !time.isBefore(EXCLUSIVE_MAX_TIME) || time.getNano() % 1_000_000 != 0) {
            throw new IllegalArgumentException("History times must fit UTC DATETIME(3)");
        }
        return LocalDateTime.ofInstant(time, ZoneOffset.UTC);
    }

    /** 신뢰된 인증 경계에서 만든 값. 이 타입 자체는 회원을 인증하지 않는다. */
    public record AuthenticatedOwner(long memberId) {
        public AuthenticatedOwner {
            if (memberId <= 0) {
                throw new IllegalArgumentException("Authenticated member ID must be positive");
            }
        }
    }

    public record Filters(Instant savedFromInclusive, Instant savedUntilExclusive, Status status, Verdict finalVerdict) {
        public Filters {
            utc(savedFromInclusive);
            utc(savedUntilExclusive);
            if (savedFromInclusive != null && savedUntilExclusive != null
                    && !savedFromInclusive.isBefore(savedUntilExclusive)) {
                throw new IllegalArgumentException("Start must precede end");
            }
            if (finalVerdict != null && status != null && status != Status.COMPLETED) {
                throw new IllegalArgumentException("A final verdict can only filter completed records");
            }
        }
    }

    public enum Status { STORED, TRANSCRIBING, PENDING_REVIEW, PROCESSING, NEEDS_ROLE, NEEDS_INFO, COMPLETED, FAILED }

    public enum Verdict { NEITHER, EMPLOYEE, CUSTOMER, BOTH }

    // UTC DATETIME(3). 미검토 원문, 파일 경로, 오류 코드는 내보내지 않고 완료 요약·검토 완료 상황만 한 줄 제목으로 정제한다.
    public record Item(long id,
                       @com.fasterxml.jackson.annotation.JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
                       LocalDateTime savedAtUtc, Status status, Verdict finalVerdict, boolean hasAudio,
                       String title) {
        public Item(long id, LocalDateTime savedAtUtc, Status status, Verdict finalVerdict, boolean hasAudio) {
            this(id, savedAtUtc, status, finalVerdict, hasAudio, null);
        }
    }

    static String summarizeTitle(String resultSummary, String reviewedContext) {
        return summarizeTitle(null, null, resultSummary, reviewedContext, null);
    }

    static String summarizeTitle(String responseJson, String assessmentsJson,
                                 String resultSummary, String reviewedContext, Verdict verdict) {
        String aiHeadline = extractSituationTitle(responseJson);
        if (aiHeadline != null) {
            return truncateTitle(aiHeadline);
        }

        String contextCandidate = cleanText(reviewedContext);
        String summaryCandidate = cleanText(resultSummary);
        String findingCandidate = extractKeyFindingReason(assessmentsJson, verdict);

        String chosen;
        if (contextCandidate != null && contextCandidate.length() >= 6
                && (summaryCandidate == null || isGenericSummary(summaryCandidate))) {
            chosen = distillHeadline(contextCandidate);
        } else if (findingCandidate != null && (summaryCandidate == null || isGenericSummary(summaryCandidate))) {
            chosen = distillHeadline(findingCandidate);
        } else if (summaryCandidate != null) {
            chosen = distillHeadline(summaryCandidate);
        } else if (contextCandidate != null) {
            chosen = distillHeadline(contextCandidate);
        } else {
            return null;
        }
        return chosen == null ? null : truncateTitle(chosen);
    }

    private static String extractSituationTitle(String responseJson) {
        if (responseJson == null || responseJson.isBlank()) {
            return null;
        }
        try {
            JsonNode node = JSON.readTree(responseJson);
            if (!node.isObject()) {
                return null;
            }
            JsonNode titleNode = node.path("situationTitle");
            if (!titleNode.isTextual()) {
                return null;
            }
            return cleanText(titleNode.asText());
        } catch (Exception ex) {
            return null;
        }
    }

    private static String extractKeyFindingReason(String assessmentsJson, Verdict verdict) {
        if (assessmentsJson == null || assessmentsJson.isBlank()) {
            return null;
        }
        try {
            JsonNode root = JSON.readTree(assessmentsJson);
            if (!root.isArray() || root.isEmpty()) {
                return null;
            }
            String preferredRole = verdict == Verdict.CUSTOMER ? "CUSTOMER"
                    : verdict == Verdict.EMPLOYEE ? "EMPLOYEE" : null;
            int bestScore = -1;
            String bestReason = null;
            for (JsonNode item : root) {
                if (!item.isObject()) {
                    continue;
                }
                String reason = cleanText(item.path("reason").asText(null));
                if (reason == null || reason.length() < 6) {
                    continue;
                }
                String level = item.path("level").asText("");
                int score = switch (level) {
                    case "SEVERE" -> 40;
                    case "CAUTION" -> 30;
                    case "MILD" -> 20;
                    default -> 5;
                };
                if (preferredRole != null && preferredRole.equals(item.path("role").asText(""))) {
                    score += 5;
                }
                if (score > bestScore) {
                    bestScore = score;
                    bestReason = reason;
                }
            }
            return bestScore >= 20 ? bestReason : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private static boolean isGenericSummary(String text) {
        return text.length() < 12 || GENERIC_SUMMARY.matcher(text).find();
    }

    private static String distillHeadline(String raw) {
        String first = extractFirstSentence(raw);
        String stripped = LEADING_META.matcher(first).replaceFirst("").strip();
        stripped = TRAILING_SITUATION_COPULA.matcher(stripped).replaceFirst("$1").strip();
        stripped = TRAILING_META.matcher(stripped).replaceFirst("").strip();
        stripped = stripped.replaceAll("(?:하고|하며|하는데|하는)$", "").strip();
        if (stripped.length() < 4) {
            return first;
        }
        return stripped;
    }

    private static String cleanText(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.replaceAll("\\s+", " ").strip();
        normalized = stripOuterQuotes(normalized);
        while (normalized.endsWith(".") || normalized.endsWith("。")) {
            normalized = normalized.substring(0, normalized.length() - 1).strip();
        }
        return normalized.isEmpty() ? null : normalized;
    }

    private static String truncateTitle(String text) {
        if (text.length() <= MAX_TITLE_LENGTH) {
            return text;
        }
        int cut = text.lastIndexOf(' ', MAX_TITLE_LENGTH - 1);
        if (cut < 22) {
            cut = MAX_TITLE_LENGTH - 1;
        }
        return text.substring(0, cut).stripTrailing() + "…";
    }

    private static String stripOuterQuotes(String text) {
        if (text.length() >= 2) {
            char first = text.charAt(0);
            char last = text.charAt(text.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')
                    || (first == '“' && last == '”')) {
                return text.substring(1, text.length() - 1).strip();
            }
        }
        return text;
    }

    private static String extractFirstSentence(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '!' || c == '?') {
                return text.substring(0, i + 1).strip();
            }
            if (c == '.') {
                boolean decimal = i > 0 && i + 1 < text.length()
                        && Character.isDigit(text.charAt(i - 1))
                        && Character.isDigit(text.charAt(i + 1));
                boolean ellipsis = i + 1 < text.length() && text.charAt(i + 1) == '.';
                if (!decimal && !ellipsis && (i + 1 == text.length() || text.charAt(i + 1) == ' ')) {
                    return text.substring(0, i).strip();
                }
            }
        }
        return text;
    }

    public record Page(List<Item> items, Cursor nextCursor) {
        public Page {
            items = List.copyOf(items);
        }
    }

    /** 서버 내부 전용 페이지 경계. 향후 HTTP 변환에서도 회원·조건 대조가 필요하다. */
    public static final class Cursor {
        private final long ownerId;
        private final Filters filters;
        private final LocalDateTime savedAt;
        private final long id;

        private Cursor(long ownerId, Filters filters, LocalDateTime savedAt, long id) {
            this.ownerId = ownerId;
            this.filters = filters;
            this.savedAt = savedAt;
            this.id = id;
        }
    }
}
