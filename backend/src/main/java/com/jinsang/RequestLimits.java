package com.jinsang;

import com.jinsang.auth.SessionAuth;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** One process. Do not trust forwarding headers supplied by the caller. */
@Component
@Order(10)
@ConditionalOnProperty(name = "jg.limits.enabled", havingValue = "true")
final class RequestLimits extends OncePerRequestFilter {
    private static final long MILLIS_PER_DAY = 86_400_000L;

    private final SessionAuth auth;
    private final Clock clock;
    private final int dailyUploads;
    private final int dailyAi;
    private final Windows windows = new Windows();
    private final DailyQuota daily = new DailyQuota();

    @Autowired
    RequestLimits(SessionAuth auth,
                  @Value("${jg.limits.daily-uploads:30}") int dailyUploads,
                  @Value("${jg.limits.daily-ai:100}") int dailyAi) {
        this(auth, Clock.systemUTC(), dailyUploads, dailyAi);
    }

    RequestLimits(SessionAuth auth, Clock clock, int dailyUploads, int dailyAi) {
        if (dailyUploads < 1 || dailyAi < 1) {
            throw new IllegalArgumentException("Daily request limits must be positive");
        }
        this.auth = auth;
        this.clock = clock;
        this.dailyUploads = dailyUploads;
        this.dailyAi = dailyAi;
    }

    static final class Windows {
        private record Slot(long minute, int count, int running) {}
        private final Map<String, Slot> slots = new HashMap<>();
        private long lastSweep = -1;

        synchronized boolean take(String key, long minute, int limit, int concurrent) {
            if (minute != lastSweep) {
                slots.values().removeIf(slot -> slot.minute != minute && slot.running == 0);
                lastSweep = minute;
            }
            if (slots.size() >= 20000 && !slots.containsKey(key)) return false;
            Slot slot = slots.getOrDefault(key, new Slot(minute, 0, 0));
            int count = slot.minute == minute ? slot.count : 0;
            if (count >= limit || slot.running >= concurrent) return false;
            slots.put(key, new Slot(minute, count + 1, slot.running + 1));
            return true;
        }

        synchronized void release(String key) {
            slots.computeIfPresent(key, (k, s) -> new Slot(s.minute, s.count, s.running - 1));
        }
    }

    static final class DailyQuota {
        private record Counter(long day, int used) {}
        private final Map<String, Counter> counters = new HashMap<>();
        private long lastSweep = -1;

        synchronized boolean tryConsume(String key, long day, int limit) {
            if (day != lastSweep) {
                counters.values().removeIf(counter -> counter.day != day);
                lastSweep = day;
            }
            if (counters.size() >= 20000 && !counters.containsKey(key)) return false;
            Counter current = counters.getOrDefault(key, new Counter(day, 0));
            int used = current.day == day ? current.used : 0;
            if (used >= limit) return false;
            counters.put(key, new Counter(day, used + 1));
            return true;
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String path = org.springframework.web.util.UrlPathHelper.defaultInstance.getPathWithinApplication(req);
        boolean login = path.equals("/api/v1/sessions");
        boolean signup = path.equals("/api/v1/members");
        boolean audio = path.equals("/api/v1/records");
        boolean ai = path.matches("/api/v1/records/[0-9]+/(stt|analyses|chat|jobs)")
                || path.equals("/api/v1/tone-laundry/rewrite")
                || path.equals("/api/v1/simulator/turn")
                || path.equals("/api/v1/simulator/evaluate");
        if (!"POST".equals(req.getMethod()) || !(login || signup || audio || ai)) {
            chain.doFilter(req, res);
            return;
        }
        long nowMs = clock.millis();
        long minute = Math.floorDiv(nowMs, 60_000L);
        long day = Math.floorDiv(nowMs, MILLIS_PER_DAY);
        String ip = (ai ? "ai" : path) + ":" + req.getRemoteAddr();
        if (!windows.take(ip, minute, login ? 15 : signup ? 6 : 40, 8)) {
            reject(res, "RATE_LIMITED", 60);
            return;
        }
        String held = null;
        try {
            if ((audio || ai) && auth.isSameOriginMutation(req)) {
                var member = auth.authenticatedMemberId(req);
                if (member.isPresent()) {
                    String key = (audio ? "upload/" : "model/") + member.get();
                    if (!windows.take(key, minute, audio ? 6 : 12, 2)) {
                        reject(res, "RATE_LIMITED", 60);
                        return;
                    }
                    held = key;
                    int dailyLimit = audio ? dailyUploads : dailyAi;
                    if (!daily.tryConsume(key, day, dailyLimit)) {
                        long secondsUntilTomorrow = Math.max(60L,
                                ((day + 1) * MILLIS_PER_DAY - nowMs + 999L) / 1000L);
                        reject(res, "DAILY_LIMIT_REACHED", secondsUntilTomorrow);
                        return;
                    }
                }
            }
            chain.doFilter(req, res);
        } finally {
            if (held != null) windows.release(held);
            windows.release(ip);
        }
    }

    private static void reject(HttpServletResponse res, String code, long retryAfterSeconds) throws IOException {
        res.setStatus(429);
        res.setHeader("Retry-After", Long.toString(retryAfterSeconds));
        res.setHeader("Cache-Control", "no-store");
        res.setContentType("application/json");
        res.getWriter().write("{\"code\":\"" + code + "\"}");
    }
}
