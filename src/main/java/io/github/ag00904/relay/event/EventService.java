package io.github.ag00904.relay.event;

import io.github.ag00904.relay.delivery.DeliveryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class EventService {

    public record PublishResult(UUID eventId, boolean duplicate, int deliveriesCreated) {
    }

    private final EventRepository events;
    private final DeliveryRepository deliveries;

    public EventService(EventRepository events, DeliveryRepository deliveries) {
        this.events = events;
        this.deliveries = deliveries;
    }

    /**
     * Stores the event and queues one delivery per subscribed endpoint, in one transaction.
     * Publishing again with the same idempotency key returns the original event and queues nothing.
     */
    @Transactional
    public PublishResult publish(String type, String payloadJson, String idempotencyKey) {
        UUID id = UUID.randomUUID();
        boolean inserted = events.insertIfAbsent(id, type, payloadJson, idempotencyKey);
        if (!inserted) {
            UUID existing = events.findIdByIdempotencyKey(idempotencyKey).orElseThrow();
            return new PublishResult(existing, true, 0);
        }
        int created = deliveries.fanOut(id, type);
        return new PublishResult(id, false, created);
    }
}
