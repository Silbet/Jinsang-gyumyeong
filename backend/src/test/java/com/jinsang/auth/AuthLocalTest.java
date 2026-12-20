package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AuthLocalTest {
    @Test
    void passwordHashRoundTripsAndUsesUniqueSalt() {
        var hasher = new PasswordHasher();
        String valid = "synthetic-123";
        String first = hasher.encode(valid);
        assertThat(first).isNotEqualTo(hasher.encode(valid)).doesNotContain(valid);
        assertThat(hasher.matches(valid, first)).isTrue();
        assertThat(hasher.matches("synthetic-321", first)).isFalse();
    }

    @Test
    void requiresBrowserRequestMarkerForSessionChanges() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new AuthController(mock(AuthService.class))).build();
        mvc.perform(delete("/api/v1/sessions/current")).andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/sessions/current").header("X-Jinsang-Request", "1")
                .header("Origin", "http://localhost")).andExpect(status().isNoContent());
    }
}
