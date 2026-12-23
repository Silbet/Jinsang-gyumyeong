package com.jinsang;

import com.jinsang.auth.SessionAuth;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** One process. Do not trust forwarding headers supplied by the caller. */
@Component
@Order(10)
@ConditionalOnProperty(name = "jg.limits.enabled", havingValue = "true")
final class RequestLimits extends OncePerRequestFilter {
    private final SessionAuth auth;
    private final Windows windows = new Windows();

    RequestLimits(SessionAuth auth) {
        this.auth = auth;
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

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String path = org.springframework.web.util.UrlPathHelper.defaultInstance.getPathWithinApplication(req);
        boolean login = path.equals("/api/v1/sessions");
        boolean signup = path.equals("/api/v1/members");
        boolean audio = path.equals("/api/v1/records");
        boolean ai = path.matches("/api/v1/records/[0-9]+/(stt|analyses|chat|jobs)");
        if (!"POST".equals(req.getMethod()) || !(login || signup || audio || ai)) {
            chain.doFilter(req, res);
            return;
        }
        long minute = System.currentTimeMillis() / 60000;
        String ip = (ai ? "ai" : path) + ":" + req.getRemoteAddr();
        if (!windows.take(ip, minute, login ? 15 : signup ? 6 : 40, 8)) {
            reject(res);
            return;
        }
        String held = null;
        try {
            if ((audio || ai) && auth.isSameOriginMutation(req)) {
                var member = auth.authenticatedMemberId(req);
                if (member.isPresent()) {
                    String key = (audio ? "upload/" : "model/") + member.get();
                    if (!windows.take(key, minute, audio ? 6 : 12, 2)) {
                        reject(res);
                        return;
                    }
                    held = key;
                }
            }
            chain.doFilter(req, res);
        } finally {
            if (held != null) windows.release(held);
            windows.release(ip);
        }
    }

    private static void reject(HttpServletResponse res) throws IOException {
        res.setStatus(429);
        res.setHeader("Retry-After", "60");
        res.setHeader("Cache-Control", "no-store");
        res.setContentType("application/json");
        res.getWriter().write("{\"code\":\"RATE_LIMITED\"}");
    }
}
