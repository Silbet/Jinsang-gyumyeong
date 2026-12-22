package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.jinsang.recording.RecordFailure;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class WithdrawalRaceTest {
    @Test
    void logoutDuringSessionLookupNeverReachesWithdrawal() {
        var request = new MockHttpServletRequest();
        request.addHeader("X-Jinsang-Request", "1");
        var service = mock(WithdrawalService.class);
        var controller = new WithdrawalController(service);
        var body = new WithdrawalController.Confirmation(1, "회원 탈퇴", null);
        assertThatThrownBy(() -> controller.withdraw(request, body))
                .isInstanceOf(RecordFailure.class).hasMessage("AUTH_REQUIRED");
        var session = mock(HttpSession.class);
        request.setSession(session);
        when(session.getAttribute(anyString())).thenReturn(new AuthController.LoginSession(1, "test"));
        when(session.getCreationTime()).thenThrow(new IllegalStateException());
        assertThatThrownBy(() -> controller.withdraw(request, body))
                .isInstanceOf(RecordFailure.class).hasMessage("AUTH_REQUIRED");
        verifyNoInteractions(service);
    }
}
