package com.jinsang.history;

import com.jinsang.recording.RecordFailure;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HistorySearchService {
    private static final int MAX_PAGE_SIZE = 100;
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
                after == null ? null : after.id, pageSize + 1);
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

    // UTC DATETIME(3). 제목, 원문, 가림 대본, 파일 경로, 오류 코드 등은 내보내지 않는다.
    public record Item(long id,
                       @com.fasterxml.jackson.annotation.JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
                       LocalDateTime savedAtUtc, Status status, Verdict finalVerdict, boolean hasAudio) {}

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
