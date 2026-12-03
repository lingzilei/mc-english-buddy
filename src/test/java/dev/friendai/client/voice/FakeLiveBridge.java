package dev.friendai.client.voice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A loopback Live bridge that answers by path, as the real one does: the game's status and control requests get the
 * current status, and announcement playback reports are recorded in arrival order and answered as the test chooses.
 */
final class FakeLiveBridge implements AutoCloseable {
    /** How the bridge answers playback reports. */
    enum Reports {
        ACCEPT,
        /** The first report is answered only after 400 ms. */
        SLOW_FIRST,
        /** Every report loses its connection without an answer, which the game sees as a network failure. */
        DROP
    }

    record Report(long sequence, boolean playing, String authorization, long arrivedNanos) {}

    private final HttpServer server;
    private final ExecutorService handlers;
    private final List<Report> reports = new CopyOnWriteArrayList<>();
    private volatile String status = "";
    private volatile Reports answer = Reports.ACCEPT;
    private volatile long firstAnsweredNanos;

    FakeLiveBridge() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // One handler per request, like the real bridge: a slow report answer must not hold up the status.
        handlers = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "fake-live-bridge");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(handlers);
        server.createContext("/", this::handle);
        server.start();
    }

    URI baseUri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    void show(String nextStatus) {
        status = nextStatus;
    }

    void answerReports(Reports mode) {
        answer = mode;
    }

    List<Report> reports() {
        return List.copyOf(reports);
    }

    long firstReportAnsweredNanos() {
        return firstAnsweredNanos;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!"/announcement-playback".equals(exchange.getRequestURI().getPath())) {
                respond(exchange, status);
                return;
            }
            JsonObject report = JsonParser.parseString(body).getAsJsonObject();
            boolean first = reports.isEmpty();
            reports.add(new Report(
                    report.get("sequence").getAsLong(),
                    report.get("playing").getAsBoolean(),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    System.nanoTime()));
            switch (answer) {
                case DROP -> {
                    // Closing the exchange unanswered drops the connection.
                    return;
                }
                case SLOW_FIRST -> {
                    if (first) {
                        sleep(400);
                        firstAnsweredNanos = System.nanoTime();
                    }
                }
                case ACCEPT -> {
                    // Answered at once below.
                }
            }
            respond(exchange, "{\"accepted\":true}");
        }
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        server.stop(0);
        handlers.shutdownNow();
    }
}
