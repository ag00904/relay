package io.github.ag00904.relay.delivery;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BackoffTest {

    private final Random random = new Random(42);

    @Test
    void doublesEachAttemptWithoutJitter() {
        assertThat(Backoff.delayFor(1, 1000, 60_000, 0, random)).isEqualTo(Duration.ofSeconds(1));
        assertThat(Backoff.delayFor(2, 1000, 60_000, 0, random)).isEqualTo(Duration.ofSeconds(2));
        assertThat(Backoff.delayFor(3, 1000, 60_000, 0, random)).isEqualTo(Duration.ofSeconds(4));
        assertThat(Backoff.delayFor(6, 1000, 60_000, 0, random)).isEqualTo(Duration.ofSeconds(32));
    }

    @Test
    void neverExceedsMaxDelay() {
        assertThat(Backoff.delayFor(20, 1000, 60_000, 0, random)).isEqualTo(Duration.ofMinutes(1));
        assertThat(Backoff.delayFor(1000, 1000, 60_000, 0.5, random)).isLessThanOrEqualTo(Duration.ofMinutes(1));
    }

    @Test
    void jitterStaysWithinBounds() {
        for (int i = 0; i < 1000; i++) {
            long ms = Backoff.delayFor(3, 1000, 60_000, 0.2, random).toMillis();
            assertThat(ms).isBetween(3200L, 4800L);
        }
    }

    @Test
    void rejectsAttemptBelowOne() {
        assertThatThrownBy(() -> Backoff.delayFor(0, 1000, 60_000, 0, random))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
