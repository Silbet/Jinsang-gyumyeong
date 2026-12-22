package com.jinsang.work;

import com.jinsang.auth.SessionAuth;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Single application instance. The same permits cover direct requests and queued work. */
@Component
public final class RecordCapacity implements WebMvcConfigurer, HandlerInterceptor {
    public static final int MAX_RUNNING = 3;
    public static final int PER_MEMBER = 2;
    private static final String HELD = RecordCapacity.class.getName() + ".member";
    private final Map<Long, Integer> byMember = new HashMap<>();
    private int running;
    private final SessionAuth auth;

    public RecordCapacity(SessionAuth auth) {
        this.auth = auth;
    }

    public synchronized boolean acquire(long member) {
        int used = byMember.getOrDefault(member, 0);
        if (running >= MAX_RUNNING || used >= PER_MEMBER) return false;
        byMember.put(member, used + 1);
        running++;
        return true;
    }

    public synchronized void release(long member) {
        int used = byMember.get(member);
        if (used == 1) byMember.remove(member);
        else byMember.put(member, used - 1);
        running--;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/v1/records/{recordId}/stt",
                "/api/v1/records/{recordId}/analyses");
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws IOException {
        if (!"POST".equals(req.getMethod()) || !auth.isSameOriginMutation(req)) return true;
        var member = auth.authenticatedMemberId(req);
        if (member.isEmpty()) return true; // Controller supplies the existing authentication error.
        if (acquire(member.get())) {
            req.setAttribute(HELD, member.get());
            return true;
        }
        res.setStatus(429);
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("Retry-After", "2");
        res.setContentType("application/json");
        res.getWriter().write("{\"code\":\"RATE_LIMITED\"}");
        return false;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception failure) {
        if (req.getAttribute(HELD) instanceof Long member) {
            req.removeAttribute(HELD);
            release(member);
        }
    }
}
