package io.github.ag00904.relay.delivery;

import java.time.Duration;
import java.util.random.RandomGenerator;

/**
 * Exponential backoff with jitter: base * 2^(attempt - 1), capped at max, then spread by +/- jitter
 * so that many failing deliveries don't all retry at the same instant.
 */
public final class Backoff {

    private Backoff() {
    }

    public static Duration delayFor(int attempt, long baseMs, long maxMs, double jitter, RandomGenerator random) {
        if (attempt < 1) {
            throw new IllegalArgumentException("attempt must be >= 1");
        }
        int exponent = Math.min(attempt - 1, 30);
        long raw = Math.min(maxMs, baseMs * (1L << exponent));
        double spread = jitter <= 0 ? 0 : (random.nextDouble() * 2 - 1) * jitter;
        long withJitter = Math.round(raw * (1 + spread));
        return Duration.ofMillis(Math.max(0, Math.min(maxMs, withJitter)));
    }
}
