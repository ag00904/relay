package io.github.ag00904.relay;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.ag00904.relay.delivery.DeliveryStatus;
import io.github.ag00904.relay.delivery.Signatures;
import io.github.ag00904.relay.support.PostgresTestBase;
import io.github.ag00904.relay.support.TestReceiver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "relay.worker.poll-interval-ms=50",
        "relay.retry.base-delay-ms=50",
        "relay.retry.max-delay-ms=500",
        "relay.retry.jitter=0",
        "relay.retry.max-attempts=4"
})
class DeliveryFlowTest extends PostgresTestBase {

    private static TestReceiver receiver;

    @Autowired
    private TestRestTemplate http;

    @BeforeAll
    static void startReceiver() throws Exception {
        receiver = new TestReceiver();
    }

    @AfterAll
    static void stopReceiver() {
        receiver.close();
    }

    @Test
    void deliversSignedWebhook() throws Exception {
        String type = uniqueType();
        String path = "/ok/" + type;
        Map<?, ?> endpoint = createEndpoint(receiver.url(path), type);
        String secret = (String) endpoint.get("secret");

        UUID eventId = publish(type, "{\"orderId\":42}", null).getBody().eventId();

        Map<?, ?> delivery = awaitStatus(eventId, DeliveryStatus.DELIVERED);
        assertThat(delivery.get("attempts")).isEqualTo(1);
        TestReceiver.Received got = receiver.received().stream()
                .filter(r -> r.path().equals(path)).findFirst().orElseThrow();
        // PostgreSQL JSONB normalises whitespace, so compare the JSON itself, not the raw text.
        assertThat(new ObjectMapper().readTree(got.body())).isEqualTo(new ObjectMapper().readTree("{\"orderId\":42}"));
        assertThat(Signatures.verify(secret, got.signature(), got.body())).isTrue();
    }

    @Test
    void retriesWithBackoffUntilReceiverRecovers() {
        String type = uniqueType();
        String path = "/flaky/2/" + type;
        createEndpoint(receiver.url(path), type);

        UUID eventId = publish(type, "{\"n\":1}", null).getBody().eventId();

        Map<?, ?> delivery = awaitStatus(eventId, DeliveryStatus.DELIVERED);
        assertThat(delivery.get("attempts")).isEqualTo(3);
        assertThat(receiver.calls(path)).isEqualTo(3);

        Map<?, ?> detail = http.getForObject("/api/v1/deliveries/" + delivery.get("id"), Map.class);
        assertThat((List<?>) detail.get("attempts")).hasSize(3);
    }

    @Test
    void marksDeadAfterMaxAttemptsAndCanBeReplayed() {
        String type = uniqueType();
        String path = "/fail/" + type;
        createEndpoint(receiver.url(path), type);

        UUID eventId = publish(type, "{}", null).getBody().eventId();

        Map<?, ?> delivery = awaitStatus(eventId, DeliveryStatus.DEAD);
        assertThat(delivery.get("attempts")).isEqualTo(4);
        assertThat(delivery.get("lastStatusCode")).isEqualTo(500);

        ResponseEntity<Void> replay = http.postForEntity(
                "/api/v1/deliveries/" + delivery.get("id") + "/replay", null, Void.class);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        await().atMost(Duration.ofSeconds(15)).until(() -> receiver.calls(path) >= 5);
    }

    @Test
    void sameIdempotencyKeyCreatesOneEventAndOneDelivery() {
        String type = uniqueType();
        String path = "/ok/" + type;
        createEndpoint(receiver.url(path), type);
        String key = "order-" + UUID.randomUUID();

        ResponseEntity<PublishBody> first = publish(type, "{\"a\":1}", key);
        ResponseEntity<PublishBody> second = publish(type, "{\"a\":1}", key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody().duplicate()).isTrue();
        assertThat(second.getBody().eventId()).isEqualTo(first.getBody().eventId());

        awaitStatus(first.getBody().eventId(), DeliveryStatus.DELIVERED);
        assertThat(deliveriesFor(first.getBody().eventId())).hasSize(1);
        assertThat(receiver.calls(path)).isEqualTo(1);
    }

    @Test
    void rejectsInvalidRequests() {
        ResponseEntity<String> badUrl = http.postForEntity("/api/v1/endpoints",
                json(Map.of("url", "ftp://example.com", "eventTypes", List.of("a"))), String.class);
        assertThat(badUrl.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<String> noType = http.postForEntity("/api/v1/events",
                json(Map.of("payload", Map.of())), String.class);
        assertThat(noType.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    // ---- helpers ----

    record PublishBody(UUID eventId, boolean duplicate, int deliveriesCreated) {
    }

    private static String uniqueType() {
        return "test." + UUID.randomUUID().toString().substring(0, 8);
    }

    private Map<?, ?> createEndpoint(String url, String type) {
        ResponseEntity<Map> res = http.postForEntity("/api/v1/endpoints",
                json(Map.of("url", url, "eventTypes", List.of(type))), Map.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return res.getBody();
    }

    private ResponseEntity<PublishBody> publish(String type, String payloadJson, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        String body = "{\"type\":\"" + type + "\",\"payload\":" + payloadJson + "}";
        return http.postForEntity("/api/v1/events", new HttpEntity<>(body, headers), PublishBody.class);
    }

    private List<Map<?, ?>> deliveriesFor(UUID eventId) {
        Map<?, ?>[] arr = http.getForObject("/api/v1/events/" + eventId + "/deliveries", Map[].class);
        return List.of(arr);
    }

    private Map<?, ?> awaitStatus(UUID eventId, DeliveryStatus status) {
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(50)).until(() -> {
            List<Map<?, ?>> ds = deliveriesFor(eventId);
            return !ds.isEmpty() && status.name().equals(ds.get(0).get("status"));
        });
        return deliveriesFor(eventId).get(0);
    }

    private static HttpEntity<Object> json(Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }
}
