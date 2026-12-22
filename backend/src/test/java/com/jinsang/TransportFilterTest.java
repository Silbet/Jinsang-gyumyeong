package com.jinsang;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TransportFilterTest {
    @Test
    void secureSessionModeRequiresTlsEvenOnLoopback() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/v1/records");
        request.setRemoteAddr("127.0.0.1");
        request.setLocalAddr("127.0.0.1");
        request.setServerName("localhost");
        request.addHeader("X-Forwarded-Proto", "https");
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();
        new TransportFilter(true).doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(chain.getRequest()).isNull();
        new TransportFilter(false).doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isSameAs(request);
        request.setSecure(true);
        chain.reset();
        new TransportFilter(true).doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isSameAs(request);
    }
}
