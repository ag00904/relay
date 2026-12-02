package io.github.ag00904.relay.endpoint;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record Endpoint(UUID id, String url, String secret, List<String> eventTypes, boolean active,
                       OffsetDateTime createdAt) {
}
