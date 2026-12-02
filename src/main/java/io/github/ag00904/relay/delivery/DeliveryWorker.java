package io.github.ag00904.relay.delivery;

import io.github.ag00904.relay.config.RelayProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Polls the queue, sends due webhooks in parallel on virtual threads, and records the outcome.
 * Safe to run on several instances at once: claiming uses SKIP LOCKED and every write is fenced
 * by the lease token.
 */
@Component
public class DeliveryWorker {

    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

    private final DeliveryRepository deliveries;
    private final WebhookSender sender;
    private final RelayProperties props;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Counter delivered;
    private final Counter retried;
    private final Counter dead;
    private final Counter leaseLost;
    private final Timer httpTimer;

    public DeliveryWorker(DeliveryRepository deliveries, WebhookSender sender, RelayProperties props,
                          MeterRegistry meters) {
        this.deliveries = deliveries;
        this.sender = sender;
        this.props = props;
        this.delivered = meters.counter("relay.deliveries", "outcome", "delivered");
        this.retried = meters.counter("relay.deliveries", "outcome", "retry");
        this.dead = meters.counter("relay.deliveries", "outcome", "dead");
        this.leaseLost = meters.counter("relay.deliveries", "outcome", "lease_lost");
        this.httpTimer = meters.timer("relay.http.duration");
    }

    @Scheduled(fixedDelayString = "${relay.worker.poll-interval-ms:200}")
    public void poll() {
        if (!props.getWorker().isEnabled()) {
            return;
        }
        // Several claim loops run side by side; each keeps draining while full batches come back,
        // so a backlog clears without waiting for the next tick.
        int loops = Math.max(1, props.getWorker().getConcurrency());
        List<Future<?>> running = new java.util.ArrayList<>();
        for (int i = 0; i < loops; i++) {
            running.add(executor.submit(() -> {
                int processed;
                do {
                    processed = pollOnce();
                } while (processed == props.getWorker().getBatchSize());
            }));
        }
        for (Future<?> f : running) {
            try {
                f.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.error("Poll loop failed", e);
            }
        }
    }

    /** Claims one batch and processes it. Public so tests can drive several pollers concurrently. */
    public int pollOnce() {
        List<ClaimedDelivery> batch = deliveries.claimDue(
                props.getWorker().getBatchSize(), Duration.ofSeconds(props.getWorker().getLeaseSeconds()));
        if (batch.isEmpty()) {
            return 0;
        }
        List<Future<?>> futures = batch.stream().<Future<?>>map(d -> executor.submit(() -> process(d))).toList();
        for (Future<?> f : futures) {
            try {
                f.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                log.error("Delivery task failed", e);
            }
        }
        return batch.size();
    }

    private void process(ClaimedDelivery d) {
        WebhookSender.Result result = sender.send(d);
        httpTimer.record(Duration.ofMillis(result.durationMs()));
        deliveries.recordAttempt(d.id(), d.attempt(), result.statusCode(), result.error(), result.durationMs());

        boolean applied;
        if (result.success()) {
            applied = deliveries.markDelivered(d.id(), d.leaseToken(), result.statusCode());
            if (applied) {
                delivered.increment();
            }
        } else {
            RelayProperties.Retry retry = props.getRetry();
            boolean isDead = d.attempt() >= retry.getMaxAttempts();
            Duration delay = isDead ? Duration.ZERO : Backoff.delayFor(d.attempt(), retry.getBaseDelayMs(),
                    retry.getMaxDelayMs(), retry.getJitter(), ThreadLocalRandom.current());
            applied = deliveries.markFailed(d.id(), d.leaseToken(), result.statusCode(), result.error(), isDead, delay);
            if (applied) {
                (isDead ? dead : retried).increment();
            }
        }
        if (!applied) {
            leaseLost.increment();
            log.warn("Lease lost for delivery {}; result discarded", d.id());
        }
    }

    @PreDestroy
    void shutdown() throws InterruptedException {
        executor.shutdown();
        executor.awaitTermination(10, TimeUnit.SECONDS);
    }
}
