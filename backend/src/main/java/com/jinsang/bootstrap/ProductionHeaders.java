package com.jinsang.bootstrap;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Profile({"prod", "railway-demo"})
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
final class ProductionHeaders extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (request.isSecure()) {
            response.setHeader("Strict-Transport-Security", "max-age=86400");
            response.setHeader("Content-Security-Policy",
                    "default-src 'none'; base-uri 'none'; object-src 'none'; frame-ancestors 'none'; "
                    + "script-src 'self'; style-src 'self' 'unsafe-inline' https://cdn.jsdelivr.net; "
                    + "connect-src 'self' blob:; img-src 'self' data:; media-src 'self' blob:; "
                    + "font-src 'self' https://cdn.jsdelivr.net data:; form-action 'self'");
            response.setHeader("Permissions-Policy", "microphone=(self), camera=(), geolocation=()");
            response.setHeader("Referrer-Policy", "no-referrer");
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("X-Frame-Options", "DENY");
        }
        chain.doFilter(request, response);
    }
}
