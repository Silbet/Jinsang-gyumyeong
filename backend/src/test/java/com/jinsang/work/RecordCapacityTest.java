package com.jinsang.work;

import com.jinsang.auth.SessionAuth;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RecordCapacityTest {
    @Test
    void directAndQueuedWorkShareBothLimitsEvenWhenAHandlerFails() throws Exception {
        var auth = mock(SessionAuth.class);
        var cap = new RecordCapacity(auth);
        var req = new MockHttpServletRequest("POST", "/api/v1/records/1/stt");
        var res = new MockHttpServletResponse();
        when(auth.isSameOriginMutation(req)).thenReturn(true);
        when(auth.authenticatedMemberId(req)).thenReturn(Optional.of(1L));
        assertThat(cap.acquire(1)).isTrue();
        assertThat(cap.preHandle(req, res, this)).isTrue();
        assertThat(cap.acquire(1)).isFalse();
        assertThat(cap.acquire(2)).isTrue();
        assertThat(cap.acquire(3)).isFalse();
        cap.afterCompletion(req, res, this, new IllegalStateException());
        assertThat(cap.acquire(3)).isTrue();
        assertThat(cap.preHandle(req, res, this)).isFalse();
        assertThat(res.getStatus()).isEqualTo(429);
        assertThat(res.getHeader("Retry-After")).isNotBlank();
        cap.release(1);
        cap.release(2);
        cap.release(3);
        assertThat(cap.acquire(1)).isTrue();
        assertThat(cap.acquire(1)).isTrue();
    }
}
