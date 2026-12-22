package com.jinsang;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RequestLimitsTest {
    @Test
    void concurrentRequestsSpanWindowsButFinishedRequestsExpire() {
        var limits = new RequestLimits.Windows();
        assertThat(limits.take("one", 1, 2, 1)).isTrue();
        assertThat(limits.take("one", 2, 2, 1)).isFalse();
        assertThat(limits.take("two", 2, 1, 1)).isTrue();
        limits.release("one");
        assertThat(limits.take("one", 2, 1, 1)).isTrue();
        limits.release("one");
        assertThat(limits.take("one", 2, 1, 1)).isFalse();
        assertThat(limits.take("one", 3, 1, 1)).isTrue();
    }
}
