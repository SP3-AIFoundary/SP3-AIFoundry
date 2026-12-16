package com.sp3.foundry.platform.aimodel.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CircuitBreakerTest {

    private final MutableClock clock = new MutableClock();
    private final CircuitBreaker breaker = new CircuitBreaker(clock);

    private void fail(int times) {
        for (int i = 0; i < times; i++) {
            assertThat(breaker.tryAcquire(30)).isTrue();
            breaker.recordFailure(50);
        }
    }

    @Test
    @DisplayName("stays closed below the minimum number of calls, however many fail")
    void needsMinimumCalls() {
        fail(CircuitBreaker.MIN_CALLS - 1);
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("opens at the failure rate, refuses calls, then allows a single trial after the open time")
    void opensAndHalfOpens() {
        fail(CircuitBreaker.MIN_CALLS);
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(breaker.tryAcquire(30)).isFalse();

        clock.advance(Duration.ofSeconds(31));
        assertThat(breaker.tryAcquire(30)).isTrue();
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.HALF_OPEN);
        assertThat(breaker.tryAcquire(30)).as("only one trial at a time").isFalse();
    }

    @Test
    @DisplayName("a successful trial closes the breaker; a failed trial re-opens it")
    void trialOutcome() {
        fail(CircuitBreaker.MIN_CALLS);
        clock.advance(Duration.ofSeconds(31));
        assertThat(breaker.tryAcquire(30)).isTrue();
        breaker.recordFailure(50);
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.OPEN);

        clock.advance(Duration.ofSeconds(31));
        assertThat(breaker.tryAcquire(30)).isTrue();
        breaker.recordSuccess();
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(breaker.tryAcquire(30)).isTrue();
    }

    @Test
    @DisplayName("mostly successful traffic does not open it")
    void healthyTraffic() {
        for (int i = 0; i < 40; i++) {
            assertThat(breaker.tryAcquire(30)).isTrue();
            if (i % 5 == 0) {
                breaker.recordFailure(50);
            } else {
                breaker.recordSuccess();
            }
        }
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.CLOSED);
    }
}
