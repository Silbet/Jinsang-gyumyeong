package com.jinsang.bootstrap;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Profile("railway-demo")
@Order(Ordered.HIGHEST_PRECEDENCE)
final class RailwayEdgeFilter extends OncePerRequestFilter {
    private final String domain;

    RailwayEdgeFilter(@Value("${RAILWAY_PUBLIC_DOMAIN}") String domain) {
        this.domain = domain;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // Only the Railway edge may expose this service. Never translate client IP or forwarded host headers.
        boolean probe = "healthcheck.railway.app".equals(request.getServerName())
                && "GET".equals(request.getMethod()) && "/api/v1/health".equals(request.getRequestURI());
        if (!probe && !(domain.equals(request.getServerName())
                && "https".equals(request.getHeader("X-Forwarded-Proto")))) {
            response.setStatus(403);
            return;
        }
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public boolean isSecure() { return true; }
            @Override public String getScheme() { return "https"; }
            @Override public int getServerPort() { return 443; }
        }, response);
    }
}
