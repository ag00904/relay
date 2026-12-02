package io.github.ag00904.relay.delivery;

import java.time.OffsetDateTime;

public record AttemptView(int attemptNo, Integer statusCode, String error, long durationMs,
                          OffsetDateTime attemptedAt) {
}
