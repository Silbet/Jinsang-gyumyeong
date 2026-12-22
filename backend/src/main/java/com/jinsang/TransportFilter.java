package com.jinsang;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class TransportFilter extends OncePerRequestFilter {
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");

    private final boolean strict;

    public TransportFilter(@Value("${server.servlet.session.cookie.secure:false}") boolean strict) {
        this.strict = strict;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String host = request.getServerName();
        boolean local = LOOPBACK.contains(request.getRemoteAddr()) && LOOPBACK.contains(request.getLocalAddr())
                && (LOOPBACK.contains(host) || "localhost".equalsIgnoreCase(host) || "[::1]".equals(host));
        if (!request.isSecure() && (strict || !local)) {
            response.setStatus(403);
            response.setHeader("Cache-Control", "no-store");
            response.setContentType("application/json");
            response.getWriter().write("{\"code\":\"HTTPS_REQUIRED\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
