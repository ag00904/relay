package io.github.ag00904.relay.delivery;

import java.time.OffsetDateTime;
import java.util.UUID;

public record DeliveryView(UUID id, UUID eventId, UUID endpointId, DeliveryStatus status, int attempts,
                           OffsetDateTime nextAttemptAt, Integer lastStatusCode, String lastError,
                           OffsetDateTime deliveredAt, OffsetDateTime createdAt) {
}
