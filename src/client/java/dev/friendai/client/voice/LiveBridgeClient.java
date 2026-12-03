package dev.friendai.client.voice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.friendai.agent.turn.LiveVoiceTurn;
import dev.friendai.client.FriendaiClient;
import dev.friendai.client.tts.SpeechRuntime;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ClientConfig.TtsSection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The game requests a microphone lease; the browser owns the WebRTC audio. */
final class LiveBridgeClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(LiveBridgeClient.class);
    private static final long POLL_MS = 300;
    // 34 nominal 300 ms polls give the bridge about ten seconds to confirm microphone release.
    private static final int FAILED_POLL_LIMIT = 34;
    private static final long RENEW_MS = 2_000;
    private static final int MAX_STATUS_BYTES = 4096;
    private static final int MAX_TAKE_BYTES = 16 * 1024;
    private static final int MAX_RESULT_CODE_POINTS = 2000;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);

    private enum Phase {
        IDLE,
        CONNECTING,
        LIVE,
        STOPPING,
        ERROR
    }

    private static final HttpResponse.BodyHandler<String> STATUS_BODY =
            HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofString(), MAX_STATUS_BYTES);

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build();
    private final URI endpoint;
    private final String token;
    private final MicCapture mic;
    private final BiConsumer<Boolean, Boolean> livePlaybackState;
    private final IntSupplier captionFadeMillis;
    private final LiveAnnouncements announcements;
    private final Object playbackReportLock = new Object();
    /** The last playback report sent; the next one leaves only after it has finished. */
    private CompletableFuture<Void> playbackReports = CompletableFuture.completedFuture(null);

    private CompletableFuture<Void> localRelease;
    private CompletableFuture<HttpResponse<String>> pending;
    private CompletableFuture<HttpResponse<String>> supervisorTake;
    private long nextSupervisorPoll;
    /** The server thread checks the same generation again before admitting the order or handing back a result. */
    private volatile long liveGeneration;

    private long nextPoll;
    private long renewAt;
    private long failedSince = Long.MIN_VALUE;
    private boolean openRequested;
    private long generation;
    private long gameContextSequence;
    private boolean micReleased = true;
    private Phase phase = Phase.IDLE;

    LiveBridgeClient(URI endpoint, String token, MicCapture mic, Consumer<Boolean> suppressLocalPlayback) {
        this(
                endpoint,
                token,
                mic,
                (audioHeld, live) -> suppressLocalPlayback.accept(audioHeld),
                () -> TtsSection.DEFAULT_CAPTION_FADE_MILLIS,
                (text, duringLive, playback) -> {});
    }

    LiveBridgeClient(
            URI endpoint,
            String token,
            MicCapture mic,
            BiConsumer<Boolean, Boolean> livePlaybackState,
            IntSupplier captionFadeMillis,
            LiveAnnouncements.Voice voice) {
        this.endpoint = endpoint;
        this.token = token;
        this.mic = mic;
        this.livePlaybackState = livePlaybackState;
        this.captionFadeMillis = captionFadeMillis;
        this.announcements = new LiveAnnouncements(voice, this::reportPlayback);
    }

    static LiveBridgeClient fromEnvironment(MicCapture mic) {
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
        return new LiveBridgeClient(
                uri,
                token,
                mic,
                SpeechRuntime::setLivePlaybackState,
                () -> FriendaiClient.clientConfig().voice.tts.captionFadeMillis,
                (text, duringLive, playback) -> {
                    if (duringLive) SpeechRuntime.speakDuringExternalPlayback(text, playback);
                    else SpeechRuntime.speak(text, playback);
                });
    }

    boolean engaged() {
        return openRequested || phase == Phase.CONNECTING || phase == Phase.LIVE || phase == Phase.STOPPING;
    }

    void open(long now) {
        if (engaged() || audioMayStillBeActive()) return;
        localRelease = mic.reserveForLive();
        if (localRelease == null) {
            VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.mic_busy"));
            return;
        }
        VoiceState.clearLiveDisconnect();
        announcements.cancelWaiting();
        openRequested = true;
        generation = 0;
        gameContextSequence = 0;
        failedSince = Long.MIN_VALUE;
        micReleased = false;
        show(Phase.CONNECTING);
        openAfterLocalRelease(now);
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
        publish("/reminder", body, "warning");
    }

    void publishGameContext(String summary) {
        if (!isLive()) return;
        JsonObject body = new JsonObject();
        body.addProperty("generation", generation);
        body.addProperty("sequence", ++gameContextSequence);
        body.addProperty("summary", summary);
        publish("/game-context", body, "context update");
    }

    void takeSupervisor(long now, Consumer<LiveSupervisorRequest> receive) {
        long expected = liveGeneration;
        if (expected == 0) return;
        if (supervisorTake != null) {
            if (!supervisorTake.isDone()) return;
            var finished = supervisorTake;
            supervisorTake = null;
            readSupervisorTake(finished, expected, receive);
        }
        if (now < nextSupervisorPoll) return;
        nextSupervisorPoll = now + POLL_MS;
        JsonObject body = new JsonObject();
        body.addProperty("generation", expected);
        supervisorTake = http.sendAsync(
                request("/supervisor-take")
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                        .build(),
                HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofString(), MAX_TAKE_BYTES));
    }

    private void readSupervisorTake(
            CompletableFuture<HttpResponse<String>> finished, long expected, Consumer<LiveSupervisorRequest> receive) {
        LiveSupervisorRequest taken;
        try {
            HttpResponse<String> response = finished.join();
            if (response.statusCode() != 200) {
                if (response.statusCode() != 409) LOGGER.debug("A live voice game request could not be taken.");
                return;
            }
            taken = LiveSupervisorRequest.read(
                    response.body(),
                    () -> liveGeneration == expected,
                    (id, result) -> publishSupervisorResult(expected, id, result));
        } catch (CompletionException | JsonParseException | IllegalArgumentException | IllegalStateException invalid) {
            LOGGER.debug("A live voice game request could not be read.");
            return;
        }
        if (taken != null) receive.accept(taken);
    }

    private void publishSupervisorResult(long expected, String id, LiveVoiceTurn.Result result) {
        if (liveGeneration != expected) return;
        String text = result.text().strip();
        boolean hasText = !text.isEmpty();
        if (!hasText) text = "The game provided no reply. Check the game chat before repeating that request.";
        if (text.codePointCount(0, text.length()) > MAX_RESULT_CODE_POINTS) {
            text = text.substring(0, text.offsetByCodePoints(0, MAX_RESULT_CODE_POINTS - 1)) + "…";
        }
        JsonObject body = new JsonObject();
        body.addProperty("generation", expected);
        body.addProperty("id", id);
        body.addProperty("status", result.succeeded() && hasText ? "completed" : "failed");
        body.addProperty("text", text);
        publish("/supervisor-result", body, "reply");
    }

    private void publish(String path, JsonObject body, String event) {
        http.sendAsync(
                        request(path)
                                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                                .build(),
                        HttpResponse.BodyHandlers.discarding())
                .whenComplete((response, failure) -> {
                    if (failure != null || (response.statusCode() != 200 && response.statusCode() != 409)) {
                        LOGGER.debug("A live voice gameplay {} could not be delivered.", event);
                    }
                });
    }

    /**
     * Tells the bridge when an announcement actually starts and stops being heard, for its echo filter. It is called
     * under the speech lock, so it only queues: reports leave one at a time in call order, which keeps an announcement's
     * start ahead of its end. A report the bridge does not take is logged with a fixed reason and never retried, and
     * it cannot hold up speech or the game.
     */
    private void reportPlayback(long sequence, boolean playing) {
        JsonObject body = new JsonObject();
        body.addProperty("sequence", sequence);
        body.addProperty("playing", playing);
        HttpRequest report = request("/announcement-playback")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        String moment = playing ? "start" : "end";
        synchronized (playbackReportLock) {
            playbackReports = playbackReports
                    .thenCompose(previous -> http.sendAsync(report, HttpResponse.BodyHandlers.discarding()))
                    .handle((response, failure) -> {
                        if (failure != null) {
                            LOGGER.warn(
                                    "Live announcement {} playback {} was not reported: the bridge did not answer",
                                    sequence,
                                    moment);
                        } else if (response.statusCode() != 200) {
                            LOGGER.info(
                                    "Live announcement {} playback {} was not reported: the bridge refused it ({})",
                                    sequence,
                                    moment,
                                    response.statusCode());
                        }
                        return null;
                    });
        }
    }

    void close() {
        if (!openRequested && phase != Phase.LIVE && phase != Phase.CONNECTING) return;
        openRequested = false;
        if (localRelease != null) {
            localRelease = null;
            micReleased = true;
            show(Phase.IDLE);
            return;
        }
        show(Phase.STOPPING);
        var previous = pending;
        pending = previous == null
                ? control(false)
                : previous.handle((response, failure) -> null).thenCompose(ignored -> control(false));
    }

    void tick(long now) {
        if (localRelease != null) {
            openAfterLocalRelease(now);
            if (localRelease != null) return;
        }
        if (pending != null && pending.isDone()) {
            CompletableFuture<HttpResponse<String>> finished = pending;
            pending = null;
            boolean valid;
            try {
                valid = apply(finished.join(), now);
            } catch (CompletionException
                    | JsonParseException
                    | IllegalArgumentException
                    | IllegalStateException
                    | ArithmeticException invalid) {
                valid = false;
            }
            if (valid) {
                failedSince = Long.MIN_VALUE;
            } else {
                fail();
                if (failedSince == Long.MIN_VALUE) failedSince = now;
                if (!micReleased && now - failedSince >= FAILED_POLL_LIMIT * POLL_MS) {
                    announcements.dropWaiting("the bridge stopped answering before it released the microphone");
                    micReleased = true;
                    generation = 0;
                    show(Phase.ERROR);
                    VoiceState.showLiveDisconnect();
                }
            }
        }
        announcements.expire(now);
        if (pending != null || !(engaged() || audioMayStillBeActive()) || now < nextPoll) return;
        nextPoll = now + POLL_MS;
        if (openRequested && now - renewAt >= 0) {
            setOpen(now);
        } else {
            pending = status();
        }
    }

    private CompletableFuture<HttpResponse<String>> status() {
        return http.sendAsync(request("/status").GET().build(), STATUS_BODY);
    }

    private CompletableFuture<HttpResponse<String>> control(boolean open) {
        JsonObject body = new JsonObject();
        body.addProperty("open", open);
        if (open && generation > 0) body.addProperty("generation", generation);
        return http.sendAsync(
                request("/control")
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                        .build(),
                STATUS_BODY);
    }

    private void setOpen(long now) {
        renewAt = now + RENEW_MS;
        nextPoll = now + POLL_MS;
        pending = control(true);
    }

    private void openAfterLocalRelease(long now) {
        if (!localRelease.isDone()) return;
        boolean failed = localRelease.isCompletedExceptionally();
        localRelease = null;
        if (failed) {
            openRequested = false;
            micReleased = true;
            show(Phase.IDLE);
            VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_mic"));
            return;
        }
        setOpen(now);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(endpoint.resolve(path))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json");
    }

    private boolean apply(HttpResponse<String> response, long now) {
        if (response.statusCode() != 200 && response.statusCode() != 409) return false;
        JsonObject status = JsonParser.parseString(response.body()).getAsJsonObject();
        boolean released = requiredBoolean(status, "mic_released");
        if (response.statusCode() == 409) {
            if (requiredString(status, "error").isBlank()) return false;
            boolean renewing = openRequested && generation != 0;
            micReleased = released;
            fail();
            if (released) {
                announcements.microphoneReleased(now);
                // The bridge refused the renewal of a session it has already closed and released. A conflict carries
                // no announcement, so read the status once to find that session's closing notice.
                if (renewing) pending = status();
            }
            return true;
        }
        Phase actual = Phase.valueOf(requiredString(status, "phase").toUpperCase(java.util.Locale.ROOT));
        boolean requested = requiredBoolean(status, "requested");
        long acceptedGeneration = generation;
        if (openRequested || (generation != 0 && status.has("generation"))) {
            var value = status.get("generation");
            if (value == null
                    || !value.isJsonPrimitive()
                    || !value.getAsJsonPrimitive().isNumber()) return false;
            acceptedGeneration = value.getAsBigDecimal().longValueExact();
            if (acceptedGeneration <= 0 || (generation != 0 && generation != acceptedGeneration)) return false;
        }
        String caption = status.has("caption") ? requiredString(status, "caption") : "";
        String childCaption = status.has("child_caption") ? requiredString(status, "child_caption") : "";
        micReleased = released && !requested;
        generation = acceptedGeneration;
        if (actual == Phase.ERROR || (openRequested && !requested)) {
            fail();
        } else if (!openRequested && micReleased) {
            show(Phase.IDLE);
        } else if (!openRequested && (actual == Phase.LIVE || actual == Phase.CONNECTING)) {
            show(Phase.STOPPING);
        } else {
            show(actual, caption, childCaption);
        }
        announcements.offer(status, now, isLive());
        if (micReleased) announcements.microphoneReleased(now);
        return true;
    }

    private static boolean requiredBoolean(JsonObject status, String name) {
        var value = status.get(name);
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("Invalid bridge status flag");
        }
        return value.getAsBoolean();
    }

    static String requiredString(JsonObject status, String name) {
        var value = status.get(name);
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Invalid bridge status text");
        }
        return value.getAsString();
    }

    private void fail() {
        if (openRequested && !micReleased) pending = control(false);
        openRequested = false;
        show(Phase.ERROR);
    }

    private void show(Phase next) {
        show(next, "", "");
    }

    private void show(Phase next, String caption, String childCaption) {
        phase = next;
        if (isLive()) {
            liveGeneration = generation;
        } else if (liveGeneration != 0) {
            liveGeneration = 0;
            supervisorTake = null;
            nextSupervisorPoll = 0;
        }
        boolean occupied = audioMayStillBeActive();
        livePlaybackState.accept(occupied, isLive());
        if (occupied) {
            VoiceState.Kind kind = isLive()
                    ? VoiceState.Kind.LIVE
                    : openRequested && next == Phase.CONNECTING
                            ? VoiceState.Kind.LIVE_CONNECTING
                            : VoiceState.Kind.LIVE_STOPPING;
            VoiceState.setLiveMicrophone(
                    kind, kind == VoiceState.Kind.LIVE ? caption : "", childCaption, captionFadeMillis.getAsInt());
            return;
        }
        boolean released = mic.releaseLiveReservation();
        VoiceState.releaseLiveMicrophone();
        if (released && next == Phase.ERROR) {
            VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.hud.live_unavailable"));
        }
    }
}
