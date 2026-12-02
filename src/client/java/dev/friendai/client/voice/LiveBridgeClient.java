package dev.friendai.client.voice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.client.tts.SpeechRuntime;
import dev.friendai.foundation.text.UserMessage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The game requests a microphone lease; the browser owns the WebRTC audio. */
final class LiveBridgeClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(LiveBridgeClient.class);
    private static final long POLL_MS = 300;
    private static final long RENEW_MS = 2_000;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);

    private enum Phase {
        IDLE,
        CONNECTING,
        LIVE,
        STOPPING,
        ERROR
    }

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build();
    private final URI endpoint;
    private final String token;
    private final Consumer<Boolean> suppressLocalPlayback;
    private CompletableFuture<HttpResponse<String>> pending;
    private long nextPoll;
    private long renewAt;
    private boolean openRequested;
    private long generation;
    private boolean micReleased = true;
    private Phase phase = Phase.IDLE;

    LiveBridgeClient(URI endpoint, String token, Consumer<Boolean> suppressLocalPlayback) {
        this.endpoint = endpoint;
        this.token = token;
        this.suppressLocalPlayback = suppressLocalPlayback;
    }

    static LiveBridgeClient fromEnvironment() {
        String address = System.getenv("FRIENDAI_LIVE_BRIDGE_URL");
        String token = System.getenv("FRIENDAI_LIVE_BRIDGE_TOKEN");
        if (address == null || token == null || !token.matches("[A-Za-z0-9_-]{32,128}")) return null;
        URI uri;
        try {
            uri = URI.create(address);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        if (!"http".equals(uri.getScheme())
                || !"127.0.0.1".equals(uri.getHost())
                || uri.getUserInfo() != null
                || uri.getPort() < 1
                || uri.getPort() > 65535
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) {
            return null;
        }
        return new LiveBridgeClient(uri, token, SpeechRuntime::setExternalPlaybackActive);
    }

    boolean engaged() {
        return openRequested || phase == Phase.CONNECTING || phase == Phase.LIVE || phase == Phase.STOPPING;
    }

    void open(long now) {
        if (engaged() || audioMayStillBeActive()) return;
        openRequested = true;
        generation = 0;
        micReleased = false;
        show(Phase.CONNECTING);
        setOpen(now);
    }

    boolean audioMayStillBeActive() {
        return openRequested || !micReleased;
    }

    boolean isLive() {
        return openRequested && phase == Phase.LIVE;
    }

    void publishWarning(String kind) {
        if (!isLive()) return;
        JsonObject body = new JsonObject();
        body.addProperty("generation", generation);
        body.addProperty("kind", kind);
        http.sendAsync(
                        request("/reminder")
                                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                                .build(),
                        HttpResponse.BodyHandlers.discarding())
                .whenComplete((response, failure) -> {
                    if (failure != null || (response.statusCode() != 200 && response.statusCode() != 409)) {
                        LOGGER.debug("A live voice gameplay warning could not be delivered.");
                    }
                });
    }

    void close() {
        if (!openRequested && phase != Phase.LIVE && phase != Phase.CONNECTING) return;
        openRequested = false;
        show(Phase.STOPPING);
        var previous = pending;
        pending = previous == null
                ? control(false)
                : previous.handle((response, failure) -> null).thenCompose(ignored -> control(false));
    }

    void tick(long now) {
        if (pending != null && pending.isDone()) {
            CompletableFuture<HttpResponse<String>> finished = pending;
            pending = null;
            try {
                apply(finished.join());
            } catch (CompletionException | IllegalArgumentException | IllegalStateException invalid) {
                fail();
            }
        }
        if (pending != null || !(engaged() || audioMayStillBeActive()) || now < nextPoll) return;
        nextPoll = now + POLL_MS;
        if (openRequested && now - renewAt >= 0) {
            setOpen(now);
        } else {
            pending = http.sendAsync(request("/status").GET().build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private CompletableFuture<HttpResponse<String>> control(boolean open) {
        JsonObject body = new JsonObject();
        body.addProperty("open", open);
        if (open && generation > 0) body.addProperty("generation", generation);
        return http.sendAsync(
                request("/control")
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private void setOpen(long now) {
        renewAt = now + RENEW_MS;
        nextPoll = now + POLL_MS;
        pending = control(true);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(endpoint.resolve(path))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json");
    }

    private void apply(HttpResponse<String> response) {
        if (response.body().length() > 4096) {
            fail();
            return;
        }
        JsonObject status = JsonParser.parseString(response.body()).getAsJsonObject();
        if (response.statusCode() != 200) {
            if (response.statusCode() == 409 && status.has("mic_released")) {
                micReleased = status.get("mic_released").getAsBoolean();
            }
            fail();
            return;
        }
        if (!status.has("phase") || !status.has("requested")) {
            fail();
            return;
        }
        Phase actual = Phase.valueOf(status.get("phase").getAsString().toUpperCase(java.util.Locale.ROOT));
        micReleased = status.has("mic_released") && status.get("mic_released").getAsBoolean();
        if (openRequested) {
            if (!status.has("generation") || status.get("generation").getAsLong() <= 0) {
                fail();
                return;
            }
            long acceptedGeneration = status.get("generation").getAsLong();
            if (generation != 0 && generation != acceptedGeneration) {
                fail();
                return;
            }
            generation = acceptedGeneration;
        }
        if (actual == Phase.ERROR || (openRequested && !status.get("requested").getAsBoolean())) {
            fail();
        } else if (!openRequested && (actual == Phase.LIVE || actual == Phase.CONNECTING)) {
            show(Phase.STOPPING);
        } else {
            show(actual);
            if (actual == Phase.LIVE) {
                String caption = status.has("caption") ? status.get("caption").getAsString() : "";
                VoiceState.setLiveCaption(caption);
            }
        }
    }

    private void fail() {
        if (openRequested) control(false);
        openRequested = false;
        show(Phase.ERROR);
    }

    private void show(Phase next) {
        suppressLocalPlayback.accept(audioMayStillBeActive());
        if (phase == next) return;
        phase = next;
        VoiceState.Kind local = VoiceState.current().kind();
        if (!openRequested
                && micReleased
                && (local == VoiceState.Kind.RECORDING || local == VoiceState.Kind.TRANSCRIBING)) return;
        switch (next) {
            case IDLE -> VoiceState.set(VoiceState.Kind.IDLE, null);
            case CONNECTING, STOPPING -> VoiceState.set(VoiceState.Kind.LIVE_CONNECTING, null);
            case LIVE -> VoiceState.set(VoiceState.Kind.LIVE, null);
            case ERROR -> VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.hud.live_unavailable"));
        }
    }
}
