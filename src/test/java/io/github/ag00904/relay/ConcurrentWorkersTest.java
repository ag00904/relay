package io.github.ag00904.relay;

import io.github.ag00904.relay.delivery.DeliveryWorker;
import io.github.ag00904.relay.endpoint.EndpointRepository;
import io.github.ag00904.relay.event.EventService;
import io.github.ag00904.relay.support.PostgresTestBase;
import io.github.ag00904.relay.support.TestReceiver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs 8 pollers against the same queue at once and checks that every delivery is sent exactly once,
 * which is what FOR UPDATE SKIP LOCKED plus lease fencing should guarantee.
 */
@SpringBootTest(properties = {
        "relay.worker.enabled=false",   // drive the worker manually from several threads
        "relay.worker.batch-size=25"
})
class ConcurrentWorkersTest extends PostgresTestBase {

    private static final int EVENTS = 1000;
    private static final int POLLERS = 8;

    @Autowired
    private EndpointRepository endpoints;
    @Autowired
    private EventService events;
    @Autowired
    private DeliveryWorker worker;

    @Test
    void eightConcurrentPollersDeliverEachEventExactlyOnce() throws Exception {
        String type = "load." + UUID.randomUUID().toString().substring(0, 8);
        String path = "/ok/" + type;
        try (TestReceiver receiver = new TestReceiver()) {
            endpoints.insert(receiver.url(path), "whsec_concurrency_test_secret", List.of(type));
            for (int i = 0; i < EVENTS; i++) {
                events.publish(type, "{\"i\":" + i + "}", null);
            }

            ExecutorService pool = Executors.newFixedThreadPool(POLLERS);
            List<Future<?>> futures = new ArrayList<>();
            for (int p = 0; p < POLLERS; p++) {
                futures.add(pool.submit(() -> {
                    while (worker.pollOnce() > 0) {
                        // keep draining
                    }
                }));
            }
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
            pool.shutdown();

            List<TestReceiver.Received> got = receiver.received().stream()
                    .filter(r -> r.path().equals(path)).toList();
            Map<String, Long> perDelivery = got.stream()
                    .collect(Collectors.groupingBy(TestReceiver.Received::deliveryId, Collectors.counting()));
            Set<Long> counts = perDelivery.values().stream().collect(Collectors.toSet());

            assertThat(got).hasSize(EVENTS);
            assertThat(perDelivery).hasSize(EVENTS);
            assertThat(counts).containsExactly(1L);
        }
    }
}
