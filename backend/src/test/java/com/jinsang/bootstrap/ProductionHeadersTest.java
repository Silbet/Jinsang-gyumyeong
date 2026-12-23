package com.jinsang.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ProductionHeadersTest {
    private final ProductionHeaders filter = new ProductionHeaders();

    @Test
    void setsBrowserSecurityHeadersOnSecureRequestsOnly() throws Exception {
        var secureRequest = new MockHttpServletRequest("GET", "/");
        secureRequest.setSecure(true);
        var secureResponse = new MockHttpServletResponse();
        filter.doFilter(secureRequest, secureResponse, new MockFilterChain());

        assertThat(secureResponse.getHeader("Strict-Transport-Security")).isEqualTo("max-age=86400");
        assertThat(secureResponse.getHeader("Content-Security-Policy"))
                .contains("default-src 'none'")
                .contains("frame-ancestors 'none'")
                .contains("script-src 'self'")
                .contains("style-src 'self' 'unsafe-inline' https://cdn.jsdelivr.net")
                .contains("font-src 'self' https://cdn.jsdelivr.net data:")
                .contains("connect-src 'self' blob:")
                .contains("media-src 'self' blob:")
                .contains("img-src 'self' data:")
                .contains("form-action 'self'");
        assertThat(secureResponse.getHeader("Permissions-Policy"))
                .isEqualTo("microphone=(self), camera=(), geolocation=()");
        assertThat(secureResponse.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(secureResponse.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(secureResponse.getHeader("X-Frame-Options")).isEqualTo("DENY");

        var plainRequest = new MockHttpServletRequest("GET", "/");
        plainRequest.setSecure(false);
        var plainResponse = new MockHttpServletResponse();
        filter.doFilter(plainRequest, plainResponse, new MockFilterChain());

        assertThat(plainResponse.getHeaderNames()).isEmpty();
    }
}
