package io.github.ag00904.relay.api;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.ag00904.relay.delivery.AttemptView;
import io.github.ag00904.relay.delivery.DeliveryRepository;
import io.github.ag00904.relay.delivery.DeliveryView;
import io.github.ag00904.relay.endpoint.Endpoint;
import io.github.ag00904.relay.endpoint.EndpointRepository;
import io.github.ag00904.relay.event.EventRepository;
import io.github.ag00904.relay.event.EventService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.URL;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class ApiController {

    private static final SecureRandom RANDOM = new SecureRandom();

    public record CreateEndpointRequest(
            @NotBlank @URL String url,
            @NotEmpty List<@NotBlank @Pattern(regexp = "[A-Za-z0-9_.*-]+") String> eventTypes,
            @Size(min = 16, max = 128) String secret) {
    }

    public record EndpointResponse(UUID id, String url, List<String> eventTypes, boolean active, String secret) {
        static EndpointResponse of(Endpoint e, boolean includeSecret) {
            return new EndpointResponse(e.id(), e.url(), e.eventTypes(), e.active(), includeSecret ? e.secret() : null);
        }
    }

    public record UpdateEndpointRequest(@NotNull Boolean active) {
    }

    public record PublishRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_.-]+") String type,
            @NotNull JsonNode payload) {
    }

    public record PublishResponse(UUID eventId, boolean duplicate, int deliveriesCreated) {
    }

    public record DeliveryDetail(DeliveryView delivery, List<AttemptView> attempts) {
    }

    private final EndpointRepository endpoints;
    private final EventRepository events;
    private final EventService eventService;
    private final DeliveryRepository deliveries;

    public ApiController(EndpointRepository endpoints, EventRepository events, EventService eventService,
                         DeliveryRepository deliveries) {
        this.endpoints = endpoints;
        this.events = events;
        this.eventService = eventService;
        this.deliveries = deliveries;
    }

    @PostMapping("/endpoints")
    public ResponseEntity<EndpointResponse> createEndpoint(@Valid @RequestBody CreateEndpointRequest req) {
        String scheme = scheme(req.url());
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "url must be http or https");
        }
        String secret = req.secret() != null ? req.secret() : "whsec_" + randomHex(24);
        Endpoint e = endpoints.insert(req.url(), secret, req.eventTypes());
        // The secret is only returned once, at creation.
        return ResponseEntity.status(HttpStatus.CREATED).body(EndpointResponse.of(e, true));
    }

    @GetMapping("/endpoints")
    public List<EndpointResponse> listEndpoints() {
        return endpoints.findAll().stream().map(e -> EndpointResponse.of(e, false)).toList();
    }

    @PatchMapping("/endpoints/{id}")
    public EndpointResponse updateEndpoint(@PathVariable UUID id, @Valid @RequestBody UpdateEndpointRequest req) {
        if (!endpoints.setActive(id, req.active())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "endpoint not found");
        }
        return EndpointResponse.of(endpoints.findById(id).orElseThrow(), false);
    }

    @PostMapping("/events")
    public ResponseEntity<PublishResponse> publish(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody PublishRequest req) {
        if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length() > 200)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key must be 1-200 characters");
        }
        EventService.PublishResult r = eventService.publish(req.type(), req.payload().toString(), idempotencyKey);
        HttpStatus status = r.duplicate() ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(new PublishResponse(r.eventId(), r.duplicate(), r.deliveriesCreated()));
    }

    @GetMapping("/events/{id}/deliveries")
    public List<DeliveryView> eventDeliveries(@PathVariable UUID id) {
        if (!events.exists(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "event not found");
        }
        return deliveries.findByEvent(id);
    }

    @GetMapping("/deliveries/{id}")
    public DeliveryDetail delivery(@PathVariable UUID id) {
        DeliveryView d = deliveries.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "delivery not found"));
        return new DeliveryDetail(d, deliveries.attempts(id));
    }

    @PostMapping("/deliveries/{id}/replay")
    public ResponseEntity<Void> replay(@PathVariable UUID id) {
        if (deliveries.findById(id).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "delivery not found");
        }
        if (!deliveries.replay(id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "only DELIVERED or DEAD deliveries can be replayed");
        }
        return ResponseEntity.accepted().build();
    }

    @GetMapping("/stats")
    public Map<String, Long> stats() {
        return deliveries.countByStatus();
    }

    private static String scheme(String url) {
        int i = url.indexOf("://");
        return i < 0 ? "" : url.substring(0, i).toLowerCase();
    }

    private static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
