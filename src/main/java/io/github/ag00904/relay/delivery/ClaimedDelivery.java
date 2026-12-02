package io.github.ag00904.relay.delivery;

import java.util.UUID;

/** A delivery leased by a worker, joined with what it needs to send the HTTP request. */
public record ClaimedDelivery(UUID id, int attempt, UUID leaseToken, UUID eventId, String eventType,
                              String payload, String url, String secret) {
}
