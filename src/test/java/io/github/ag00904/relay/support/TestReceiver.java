package io.github.ag00904.relay.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Local webhook receiver for tests.
 * <ul>
 *   <li>{@code /ok/...} always returns 200</li>
 *   <li>{@code /flaky/N/...} returns 500 for the first N calls on that path, then 200</li>
 *   <li>{@code /fail/...} always returns 500</li>
 * </ul>
 */
public class TestReceiver implements AutoCloseable {

    public record Received(String path, String body, String signature, String deliveryId) {
    }

    private final HttpServer server;
    private final Map<String, AtomicInteger> callsByPath = new ConcurrentHashMap<>();
    private final List<Received> received = new CopyOnWriteArrayList<>();

    public TestReceiver() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    public String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    public int calls(String path) {
        AtomicInteger n = callsByPath.get(path);
        return n == null ? 0 : n.get();
    }

    public List<Received> received() {
        return received;
    }

    private void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        int call = callsByPath.computeIfAbsent(path, p -> new AtomicInteger()).incrementAndGet();
        received.add(new Received(path, body,
                ex.getRequestHeaders().getFirst("Relay-Signature"),
                ex.getRequestHeaders().getFirst("Relay-Delivery-Id")));

        int status = 200;
        if (path.startsWith("/fail")) {
            status = 500;
        } else if (path.startsWith("/flaky/")) {
            int failures = Integer.parseInt(path.split("/")[2]);
            status = call <= failures ? 500 : 200;
        }
        ex.sendResponseHeaders(status, -1);
        ex.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
