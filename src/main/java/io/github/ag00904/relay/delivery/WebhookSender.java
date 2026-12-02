package io.github.ag00904.relay.delivery;

import io.github.ag00904.relay.config.RelayProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;

/** Sends one signed HTTP POST. Never throws: every outcome is returned as a {@link Result}. */
@Component
public class WebhookSender {

    public record Result(boolean success, Integer statusCode, String error, long durationMs) {
    }

    private final HttpClient client;
    private final Duration requestTimeout;
    private final Clock clock;

    public WebhookSender(RelayProperties props) {
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(props.getHttp().getConnectTimeoutMs()))
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.requestTimeout = Duration.ofMillis(props.getHttp().getRequestTimeoutMs());
        this.clock = Clock.systemUTC();
    }

    public Result send(ClaimedDelivery d) {
        long timestamp = clock.instant().getEpochSecond();
        long start = System.nanoTime();
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(d.url()))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Relay/0.1")
                    .header("Relay-Event-Id", d.eventId().toString())
                    .header("Relay-Event-Type", d.eventType())
                    .header("Relay-Delivery-Id", d.id().toString())
                    .header("Relay-Attempt", Integer.toString(d.attempt()))
                    .header("Relay-Signature", Signatures.sign(d.secret(), timestamp, d.payload()))
                    .POST(HttpRequest.BodyPublishers.ofString(d.payload()))
                    .build();
            HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
            int code = response.statusCode();
            boolean ok = code >= 200 && code < 300;
            return new Result(ok, code, ok ? null : "HTTP " + code, elapsedMs(start));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(false, null, "interrupted", elapsedMs(start));
        } catch (IOException | IllegalArgumentException e) {
            return new Result(false, null, e.getClass().getSimpleName() + ": " + e.getMessage(), elapsedMs(start));
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
