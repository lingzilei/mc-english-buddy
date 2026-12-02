package dev.friendai.features.speech.live;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** An explicitly opened Live conversation. The game owns when to capture and when to play. */
public final class GptLiveSession implements AutoCloseable {
    public static final int SAMPLE_RATE = 24_000;
    private static final Duration HANDSHAKE_TIMEOUT = Duration.ofSeconds(8);
    private static final Duration AUDIO_SEND_TIMEOUT = Duration.ofMillis(750);
    private static final Duration FINALIZATION_TIMEOUT = Duration.ofSeconds(5);
    private static final int MAX_EVENT_CHARACTERS = 1_048_576;

    public interface Listener {
        void audio(byte[] pcm);

        void inputTranscript(String delta);

        void outputTranscript(String delta);

        void delegation();
    }

    public record End(Double billedSeconds, boolean finalized) {}

    private final Listener listener;
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private final CompletableFuture<End> ended = new CompletableFuture<>();
    private final AtomicBoolean closing = new AtomicBoolean();
    private final CompletableFuture<WebSocket> connection = new CompletableFuture<>();

    public GptLiveSession(
            HttpClient http,
            URI endpoint,
            String key,
            String model,
            String voice,
            String instructions,
            Listener listener) {
        this.listener = Objects.requireNonNull(listener, "listener");
        String start = GptLiveWire.start(model, voice, instructions);
        http.newWebSocketBuilder()
                .connectTimeout(HANDSHAKE_TIMEOUT)
                .header("Authorization", "Bearer " + key)
                .buildAsync(endpoint, new Events(start))
                .whenComplete((socket, error) -> {
                    if (error != null) {
                        connection.completeExceptionally(error);
                        fail("GPT-Live connection could not start");
                    } else {
                        connection.complete(socket);
                    }
                });
        ready.orTimeout(HANDSHAKE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).whenComplete((ignored, error) -> {
            if (error != null) fail("GPT-Live session did not start");
        });
    }

    public CompletableFuture<Void> ready() {
        return ready.copy();
    }

    public CompletableFuture<End> ended() {
        return ended.copy();
    }

    /** Called off the game thread. A blocked network cannot accumulate an old microphone backlog. */
    public synchronized void sendAudio(byte[] pcm) {
        if (!ready.isDone() || ready.isCompletedExceptionally() || closing.get()) {
            return;
        }
        WebSocket socket = connection.getNow(null);
        if (socket == null) {
            return;
        }
        try {
            socket.sendText(GptLiveWire.audio(pcm), true)
                    .orTimeout(AUDIO_SEND_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                    .join();
        } catch (RuntimeException failure) {
            fail("GPT-Live audio send failed");
        }
    }

    /** Stop accepting new audio immediately, then ask the provider to finalize its bill. */
    @Override
    public void close() {
        if (!closing.compareAndSet(false, true)) {
            return;
        }
        CompletableFuture.delayedExecutor(FINALIZATION_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                .execute(() -> {
                    if (!ended.isDone()) fail("GPT-Live close was not confirmed");
                });
        CompletableFuture.runAsync(this::closeSocket);
    }

    private synchronized void closeSocket() {
        WebSocket socket = connection.isCompletedExceptionally() ? null : connection.getNow(null);
        if (socket == null || !ready.isDone() || ready.isCompletedExceptionally()) {
            fail("GPT-Live closed before start");
            return;
        }
        socket.sendText("{\"type\":\"session.close\"}", true).whenComplete((ignored, error) -> {
            if (error != null) fail("GPT-Live close could not be sent");
        });
    }

    private void finalUsage(WebSocket socket, Double seconds) {
        closing.set(true);
        ready.completeExceptionally(new IllegalStateException("GPT-Live ended before start"));
        if (ended.complete(new End(seconds, true))) {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "");
        }
    }

    private void fail(String reason) {
        closing.set(true);
        if (ended.complete(new End(null, false))) {
            ready.completeExceptionally(new IllegalStateException(reason));
            connection.thenAccept(WebSocket::abort);
        }
    }

    private final class Events implements WebSocket.Listener {
        private final String start;
        private final StringBuilder message = new StringBuilder();

        private Events(String start) {
            this.start = start;
        }

        @Override
        public void onOpen(WebSocket socket) {
            if (closing.get()) {
                socket.abort();
                return;
            }
            socket.sendText(start, true).whenComplete((ignored, error) -> {
                if (error != null) fail("GPT-Live start could not be sent");
            });
            socket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            if (message.length() + data.length() > MAX_EVENT_CHARACTERS) {
                fail("GPT-Live event exceeded the size limit");
                return null;
            }
            message.append(data);
            if (last) {
                try {
                    GptLiveWire.receive(
                            message.toString(),
                            !closing.get(),
                            listener,
                            () -> ready.complete(null),
                            seconds -> finalUsage(socket, seconds));
                } catch (RuntimeException malformed) {
                    fail("GPT-Live sent an invalid event");
                }
                message.setLength(0);
            }
            if (!ended.isDone()) socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) {
            if (!ended.isDone()) fail("GPT-Live connection closed without final usage");
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            fail("GPT-Live connection failed");
        }
    }
}
