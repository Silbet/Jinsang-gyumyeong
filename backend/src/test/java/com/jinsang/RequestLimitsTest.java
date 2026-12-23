package com.jinsang;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.jinsang.auth.SessionAuth;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestLimitsTest {
    @Test
    void concurrentRequestsSpanWindowsButFinishedRequestsExpire() {
        var limits = new RequestLimits.Windows();
        assertThat(limits.take("one", 1, 2, 1)).isTrue();
        assertThat(limits.take("one", 2, 2, 1)).isFalse();
        assertThat(limits.take("two", 2, 1, 1)).isTrue();
        limits.release("one");
        assertThat(limits.take("one", 2, 1, 1)).isTrue();
        limits.release("one");
        assertThat(limits.take("one", 2, 1, 1)).isFalse();
        assertThat(limits.take("one", 3, 1, 1)).isTrue();
    }

    @Test
    void dailyQuotaCapsPerMemberAndResetsOnNextUtcDay() {
        var quota = new RequestLimits.DailyQuota();
        assertThat(quota.tryConsume("upload/1", 10, 2)).isTrue();
        assertThat(quota.tryConsume("upload/1", 10, 2)).isTrue();
        assertThat(quota.tryConsume("upload/1", 10, 2)).isFalse();
        assertThat(quota.tryConsume("upload/2", 10, 2)).isTrue();
        assertThat(quota.tryConsume("upload/1", 11, 2)).isTrue();
    }

    @Test
    void filterReturnsDailyLimitReachedWithoutLeakingConcurrencySlots() throws Exception {
        var auth = mock(SessionAuth.class);
        when(auth.isSameOriginMutation(any())).thenReturn(true);
        when(auth.authenticatedMemberId(any())).thenReturn(Optional.of(42L));

        var now = new AtomicReference<>(Instant.parse("2026-12-23T12:00:00Z"));
        var mutableClock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        var filter = new RequestLimits(auth, mutableClock, 1, 2);

        var upload1 = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/records"), upload1, new MockFilterChain());
        assertThat(upload1.getStatus()).isEqualTo(200);

        var upload2 = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/records"), upload2, new MockFilterChain());
        assertThat(upload2.getStatus()).isEqualTo(429);
        assertThat(upload2.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(Long.parseLong(upload2.getHeader("Retry-After"))).isEqualTo(43200L);
        assertThat(upload2.getContentAsString()).isEqualTo("{\"code\":\"DAILY_LIMIT_REACHED\"}");

        // AI quota is tracked independently from uploads, and rejected uploads did not leak IP/concurrency slots.
        var chatRes = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/records/1/chat"), chatRes, new MockFilterChain());
        assertThat(chatRes.getStatus()).isEqualTo(200);

        var laundryRes = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/tone-laundry/rewrite"), laundryRes, new MockFilterChain());
        assertThat(laundryRes.getStatus()).isEqualTo(200);

        var aiBlocked = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/records/1/jobs"), aiBlocked, new MockFilterChain());
        assertThat(aiBlocked.getStatus()).isEqualTo(429);
        assertThat(aiBlocked.getContentAsString()).isEqualTo("{\"code\":\"DAILY_LIMIT_REACHED\"}");

        // Next UTC day restores both quotas cleanly.
        now.set(Instant.parse("2026-12-24T00:00:01Z"));
        var nextDayUpload = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/records"), nextDayUpload, new MockFilterChain());
        assertThat(nextDayUpload.getStatus()).isEqualTo(200);

        var nextDayAi = new MockHttpServletResponse();
        filter.doFilter(post("/api/v1/records/1/jobs"), nextDayAi, new MockFilterChain());
        assertThat(nextDayAi.getStatus()).isEqualTo(200);
    }

    private static MockHttpServletRequest post(String path) {
        var req = new MockHttpServletRequest("POST", path);
        req.setRemoteAddr("198.51.100.10");
        return req;
    }
}
