package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class PasswordResetQueueTest {
    @Test
    void reservesCapacityForAnotherSourceAndDrainsAcceptedWork() {
        var users = mock(AppUserRepository.class);
        var release = new CountDownLatch(1);
        when(users.findByEmail(anyString())).thenAnswer(call -> {
            release.await(5, TimeUnit.SECONDS);
            return Optional.empty();
        });
        var factory = new StaticListableBeanFactory();
        factory.addBean("mail", (PasswordResetDelivery) (email, url) -> {});
        var service = new PasswordResetService(users, null, null, null,
                factory.getBeanProvider(PasswordResetDelivery.class), "https://test.invalid");
        try {
            for (int i = 0; i < 4; i++) assertThat(service.enqueue(i + "@example.org", "one")).isTrue();
            assertThat(service.enqueue(" 0@EXAMPLE.ORG ", "one")).isTrue();
            assertThat(service.enqueue("other@example.org", "one")).isFalse();
            assertThat(service.enqueue("other@example.org", "two")).isTrue();
        } finally {
            release.countDown();
            service.close();
        }
        verify(users, times(5)).findByEmail(anyString());
    }
}
