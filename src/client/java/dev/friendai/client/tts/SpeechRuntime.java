package dev.friendai.client.tts;

import dev.friendai.agent.llm.stream.SpeechStreamBuffer;
import dev.friendai.client.FriendaiClient;
import dev.friendai.client.audio.LocalTtsEngine;
import dev.friendai.client.audio.VoiceModelManager;
import dev.friendai.client.ui.ClientToasts;
import dev.friendai.client.voice.VoiceRuntime;
import dev.friendai.client.voice.VoiceState;
import dev.friendai.common.Components;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.speech.ResolvedTts;
import dev.friendai.features.speech.SpatialAudio;
import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.features.speech.VoiceReadiness;
import dev.friendai.features.speech.tts.PlaybackGate;
import dev.friendai.features.speech.tts.SpeechEngine;
import dev.friendai.features.speech.tts.SpeechGate;
import dev.friendai.features.speech.tts.SpeechQueue;
import dev.friendai.features.speech.tts.SpeechText;
import dev.friendai.features.speech.tts.TtsClip;
import dev.friendai.features.speech.tts.VoiceModel;
import dev.friendai.features.speech.tts.VoiceModels;
import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.infrastructure.config.VoiceConfig;
import dev.friendai.infrastructure.speech.CloudTtsEngine;
import dev.friendai.infrastructure.speech.TtsClient;
import dev.friendai.infrastructure.speech.VoiceHttp;
import dev.friendai.protocol.speech.CompanionSpeechStreamView;
import dev.friendai.protocol.speech.CompanionSpeechView;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The client's speech output: one worker synthesizes and plays replies in order. The render thread only
 * resolves the settings, enqueues text, and shows toasts; everything else happens on the worker.
 * Spatial replies sample the world on the client tick and the worker reads the volatile mix snapshot.
 */
public final class SpeechRuntime {
    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/tts");
    private static final long ERROR_TOAST_INTERVAL_MS = 10_000;

    private static final Object LOCK = new Object();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "friendai-tts");
        thread.setDaemon(true);
        return thread;
    });
    private static final HttpClient HTTP =
            HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();
    private static final TtsClient TTS = TtsClient.withBuiltins(new VoiceHttp(HTTP, Duration.ofSeconds(20)));
    private static final SpeechOutput OUTPUT = new SpeechOutput();

    private static final SpeechQueue<Chunk> QUEUE = new SpeechQueue<>();
    private static boolean draining;
    private static int generation;
    private static SpeechEngine cachedEngine;
    private static String cachedKey;
    private static long lastToastAt;
    private static String lastToastKey;
    private static volatile Plan playingPlan;
    /** The synthesis a stop would otherwise have to wait for; cancelling it releases the speech worker at once. */
    private static volatile CompletableFuture<TtsClip> pendingClip;

    private static volatile SpatialAudio.Mix mix = SpatialAudio.CENTER;
    private static ClientSessionId sessionId;
    private static boolean externalPlaybackActive;
    private static boolean closed;
    private static final SpeechStreamBuffer STREAM = new SpeechStreamBuffer();
    private static long streamSession = -1;
    private static long currentStreamId = -1;
    private static final java.util.List<String> deferredSpeech = new java.util.ArrayList<>();

    private SpeechRuntime() {}

    /**
     * One resolved reply's settings, including which playback backend the owner chose, which companion speaks and
     * how far its voice carries.
     */
    private record Plan(
            ResolvedTts settings,
            double volume,
            String device,
            String backend,
            boolean spatial,
            UUID companionId,
            int range) {}

    /** One queued utterance; the plan travels with it so a newer reply cannot repoint older chunks. */
    private record Chunk(String text, Plan plan, ClientSessionId sessionId) {}

    /** Where local voices are downloaded to and loaded from. */
    public static VoiceModelManager models() {
        return LocalModels.INSTANCE;
    }

    private static final class LocalModels {
        // Local installation paths are only needed when a local model is queried or loaded.
        private static final VoiceModelManager INSTANCE = new VoiceModelManager(
                FabricLoader.getInstance()
                        .getGameDir()
                        .resolve("friendai")
                        .resolve("models")
                        .resolve("tts"),
                HTTP);
    }

    /** Queues a reply for speech. Called on the client thread. */
    public static void speak(String text) {
        if (!allowsLocalPlayback()) return;
        ClientConfig.TtsSection cfg = section();
        if (cfg == null || !cfg.enabled) {
            return;
        }
        List<String> chunks = SpeechText.cleanAndSplit(text, cfg.maxChars);
        if (chunks.isEmpty()) {
            return;
        }
        enqueue(chunks, resolve(cfg, false, null, 0), currentSession());
    }

    /** Speaks the localized sample sentence, whether or not speech is enabled, and reports the outcome. */
    public static void test() {
        ClientConfig.TtsSection cfg = section();
        if (cfg == null) {
            return;
        }
        test(cfg);
    }

    /** Tests unsaved settings without publishing them to the running client. */
    public static void test(ClientConfig.TtsSection cfg) {
        if (!allowsLocalPlayback()) return;
        stop();
        Plan plan = resolve(cfg, false, null, 0);
        String sample = Component.translatable("friendai.voice.tts.sample").getString();
        int gen;
        ClientSessionId expectedSession;
        PlaybackGate.Permit permit;
        synchronized (LOCK) {
            gen = generation;
            expectedSession = sessionId;
            permit = OUTPUT.permit();
        }
        WORKER.execute(() -> {
            try {
                playOne(sample, plan, gen, expectedSession, permit);
                if (isCurrent(gen, expectedSession)) {
                    Minecraft.getInstance().execute(() -> {
                        if (isCurrent(gen, expectedSession)) {
                            ClientToasts.show(Component.translatable("friendai.config.voice.tts.test_result"));
                        }
                    });
                }
            } catch (UserFacingException e) {
                UserMessage message = e.userMessage();
                if (isCurrent(gen, expectedSession)) {
                    Minecraft.getInstance().execute(() -> {
                        if (isCurrent(gen, expectedSession)) ClientToasts.show(Components.of(message));
                    });
                }
            } catch (RuntimeException e) {
                LOGGER.warn("Speech test failed: {}", e.toString());
                if (isCurrent(gen, expectedSession)) {
                    Minecraft.getInstance().execute(() -> {
                        if (isCurrent(gen, expectedSession)) {
                            ClientToasts.show(Components.of(UserMessage.of("friendai.voice.tts.error.failed")));
                        }
                    });
                }
            }
        });
    }

    /**
     * True while a reply is queued or being spoken. Hands-free listening uses it to stand down: with open speakers the
     * companion's own voice would otherwise reach the microphone and wake it up.
     */
    public static boolean isSpeaking() {
        if (playingPlan != null) {
            return true;
        }
        synchronized (LOCK) {
            return QUEUE.size() > 0;
        }
    }

    /** Gives the real-time voice bridge exclusive playback until it confirms release. Called on the client thread. */
    public static void setExternalPlaybackActive(boolean active) {
        synchronized (LOCK) {
            if (closed || sessionId == null || externalPlaybackActive == active) return;
            externalPlaybackActive = active;
        }
        if (active) stop();
    }

    /** Drops what is queued and cuts off what is playing. */
    public static void stop() {
        synchronized (LOCK) {
            generation++;
            QUEUE.clear();
        }
        reportIncompleteStream();
        STREAM.invalidate();
        streamSession = -1;
        deferredSpeech.clear();
        playingPlan = null;
        mix = SpatialAudio.CENTER;
        cancelPendingSynthesis();
        OUTPUT.stop();
    }

    /**
     * Releases the speech worker from a provider that has not answered yet. The worker's {@code join} then throws, the
     * stale chunk is dropped by the generation check, and the queue is drained for the next reply.
     */
    private static void cancelPendingSynthesis() {
        CompletableFuture<TtsClip> pending = pendingClip;
        if (pending != null) {
            pending.cancel(true);
        }
    }

    /** Called when the settings change: releases the engine so the next reply uses the new one. */
    public static void invalidate() {
        stop();
        SpeechEngine closing;
        synchronized (LOCK) {
            closing = cachedEngine;
            cachedEngine = null;
            cachedKey = null;
        }
        if (closing != null) {
            // Closing a local engine waits for a synthesis holding it, so it must not run on the render thread.
            WORKER.execute(closing::close);
        }
    }

    public static void onConnect(ClientSessionId connectedSession) {
        synchronized (LOCK) {
            if (closed) return;
            sessionId = connectedSession;
            externalPlaybackActive = false;
            generation++;
            QUEUE.clear();
        }
        cancelPendingSynthesis();
        OUTPUT.stop();
    }

    public static void onDisconnect(ClientSessionId disconnectedSession) {
        synchronized (LOCK) {
            if (!disconnectedSession.equals(sessionId)) return;
            sessionId = null;
            externalPlaybackActive = false;
        }
        reportIncompleteStream();
        STREAM.invalidate();
        streamSession = -1;
        deferredSpeech.clear();
        invalidate();
    }

    /** Releases application-wide playback and worker resources at client shutdown. */
    public static void close() {
        synchronized (LOCK) {
            if (closed) return;
            closed = true;
            sessionId = null;
            externalPlaybackActive = false;
        }
        invalidate();
        OUTPUT.close();
        WORKER.shutdown();
        try {
            WORKER.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A speech packet from the server, on the client thread, tied to its originating connection. */
    public static void onCompanionSpeech(ClientSessionId expectedSession, CompanionSpeechView payload) {
        speak(
                payload.companion(),
                payload.text(),
                payload.addressee(),
                payload.companionId(),
                payload.audibleRange(),
                expectedSession);
    }

    /**
     * A streamed sentence. Sessions are separated; {@link SpeechStreamBuffer} drops duplicates and keeps order.
     * With {@code streamReplies} off the sentences wait locally and are spoken together at the stream's last
     * sentence, so the owner hears one buffered reply rather than a server-side buffer.
     */
    public static void onCompanionStreamSentence(ClientSessionId expectedSession, CompanionSpeechStreamView payload) {
        if (!allowsLocalPlayback() || !isCurrentSession(expectedSession)) return;
        ClientConfig.TtsSection cfg = section();
        if (cfg == null || !cfg.enabled) return;
        if (payload.sessionId() != streamSession) {
            streamSession = payload.sessionId();
            currentStreamId = payload.streamId();
            STREAM.beginSession(payload.sessionId());
            deferredSpeech.clear();
        }
        SpeechStreamBuffer.Result result = STREAM.offer(new SpeechStreamBuffer.Sentence(
                payload.streamId(), payload.sessionId(), payload.sequence(), payload.text(), payload.last()));
        boolean streaming = streamReplies();
        for (SpeechStreamBuffer.Sentence sentence : result.ready()) {
            if (sentence.text().isBlank()) {
                continue;
            }
            if (streaming) {
                speak(
                        payload.companion(),
                        sentence.text(),
                        payload.addressee(),
                        payload.companionId(),
                        payload.audibleRange(),
                        expectedSession);
            } else {
                deferredSpeech.add(sentence.text());
            }
        }
        if (payload.last() && !streaming) {
            for (String text : deferredSpeech) {
                speak(
                        payload.companion(),
                        text,
                        payload.addressee(),
                        payload.companionId(),
                        payload.audibleRange(),
                        expectedSession);
            }
            deferredSpeech.clear();
        }
    }

    private static void speak(
            String companion,
            String text,
            UUID addressee,
            UUID companionId,
            int audibleRange,
            ClientSessionId expectedSession) {
        if (!allowsLocalPlayback()) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        ClientConfig.TtsSection cfg = section();
        if (cfg == null || !cfg.enabled) {
            return;
        }
        boolean shouldSpeak = SpeechGate.shouldSpeak(
                addressee,
                minecraft.player.getUUID(),
                cfg.speakGuests,
                VoiceRuntime.mic().isRecording());
        if (!shouldSpeak) {
            return;
        }
        Entity source = null;
        if (cfg.spatial) {
            source = minecraft.level.getEntity(companionId);
            if (!(source instanceof CompanionEntity)) {
                return;
            }
        }
        List<String> chunks = SpeechText.cleanAndSplit(text, cfg.maxChars);
        if (chunks.isEmpty()) {
            return;
        }
        int range = Math.max(1, Math.min(128, audibleRange));
        if (source != null) {
            mix = mixFor(minecraft.player, source, range);
        } else {
            mix = SpatialAudio.CENTER;
        }
        enqueue(chunks, resolve(cfg, source != null, companionId, range), expectedSession);
    }

    /**
     * Keeps a playing spatial reply aligned with the player and the companion. Runs on the client thread;
     * the playback worker only reads the volatile {@link #mix} snapshot this writes.
     */
    public static void tick() {
        Plan plan = playingPlan;
        if (plan == null || plan.companionId() == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        if (!(minecraft.level.getEntity(plan.companionId()) instanceof CompanionEntity source)
                || source.isDeadOrDying()
                || source.isRemoved()) {
            stop();
            return;
        }
        if (plan.spatial()) {
            mix = mixFor(minecraft.player, source, plan.range());
        }
    }

    private static void enqueue(List<String> chunks, Plan plan, ClientSessionId expectedSession) {
        synchronized (LOCK) {
            if (closed || externalPlaybackActive || expectedSession == null || !expectedSession.equals(sessionId)) {
                return;
            }
            for (String chunk : chunks) {
                QUEUE.add(new Chunk(chunk, plan, expectedSession));
            }
            if (draining) {
                return;
            }
            draining = true;
        }
        WORKER.execute(SpeechRuntime::drain);
    }

    private static void drain() {
        try {
            while (true) {
                Chunk chunk;
                int gen;
                PlaybackGate.Permit permit;
                synchronized (LOCK) {
                    chunk = QUEUE.poll();
                    if (chunk == null) {
                        return;
                    }
                    if (closed || !chunk.sessionId().equals(sessionId)) continue;
                    gen = generation;
                    // The permit is taken before synthesis; a stop invalidates it before the device opens.
                    permit = OUTPUT.permit();
                }
                try {
                    playOne(chunk.text(), chunk.plan(), gen, chunk.sessionId(), permit);
                } catch (UserFacingException e) {
                    if (!isCurrent(gen, chunk.sessionId())) continue;
                    synchronized (LOCK) {
                        QUEUE.clear();
                    }
                    toastOnce(e.userMessage(), gen, chunk.sessionId());
                } catch (RuntimeException e) {
                    if (!isCurrent(gen, chunk.sessionId())) continue;
                    LOGGER.warn("Speech failed: {}", e.toString());
                    synchronized (LOCK) {
                        QUEUE.clear();
                    }
                    toastOnce(UserMessage.of("friendai.voice.tts.error.failed"), gen, chunk.sessionId());
                } finally {
                    playingPlan = null;
                }
            }
        } finally {
            boolean resubmit;
            synchronized (LOCK) {
                resubmit = QUEUE.size() > 0;
                if (!resubmit) {
                    draining = false;
                }
            }
            if (resubmit) {
                WORKER.execute(SpeechRuntime::drain);
            }
        }
    }

    private static void playOne(
            String text, Plan plan, int gen, ClientSessionId expectedSession, PlaybackGate.Permit permit) {
        if (!isCurrent(gen, expectedSession)) return;
        if (plan == null) {
            throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
        }
        playingPlan = plan;
        ResolvedTts settings = plan.settings();
        boolean installed = true;
        if (settings.local()) {
            VoiceModel model = VoiceModels.byId(settings.voice())
                    .orElseThrow(() -> new UserFacingException(UserMessage.of("friendai.voice.tts.error.no_voice")));
            installed = models().isInstalled(model);
        }
        UserMessage readiness = VoiceReadiness.tts(settings, installed);
        if (readiness != null) {
            throw new UserFacingException(readiness);
        }
        SpeechEngine engine = engine(settings);
        TtsClip clip;
        CompletableFuture<TtsClip> synthesis = engine.synthesize(text);
        // A stop cancels this future; the join below then returns at once instead of waiting out the provider.
        pendingClip = synthesis;
        synchronized (LOCK) {
            // A stop between the request and the assignment above would otherwise be missed, leaving the worker to
            // wait for an answer nobody will hear.
            if (!isCurrentLocked(gen, expectedSession)) {
                synthesis.cancel(true);
            }
        }
        try {
            clip = synthesis.join();
        } catch (CancellationException stopped) {
            // The reply was stopped before the provider answered; there is nothing to report and nothing to play.
            throw stopped;
        } catch (CompletionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof UserFacingException uf) {
                throw uf;
            }
            LOGGER.warn("Speech synthesis failed: {}", cause == null ? e.toString() : cause.toString());
            throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
        } finally {
            if (pendingClip == synthesis) {
                pendingClip = null;
            }
        }
        synchronized (LOCK) {
            if (!isCurrentLocked(gen, expectedSession)) {
                return;
            }
        }
        playingPlan = plan;
        try {
            OUTPUT.play(
                    clip,
                    plan.backend(),
                    new SpeechBackend.Request(
                            plan.volume(),
                            plan.device(),
                            plan.spatial() ? SpeechRuntime::currentMix : null,
                            plan.companionId(),
                            plan.range()),
                    permit);
        } finally {
            playingPlan = null;
        }
    }

    private static SpatialAudio.Mix currentMix() {
        SpatialAudio.Mix current = mix;
        return current == null ? SpatialAudio.CENTER : current;
    }

    private static SpatialAudio.Mix mixFor(Player player, Entity source, int range) {
        Vec3 ears = player.getEyePosition();
        Vec3 mouth = source.getEyePosition();
        return SpatialAudio.mix(ears.x, ears.y, ears.z, player.getYRot(), mouth.x, mouth.y, mouth.z, range);
    }

    private static SpeechEngine engine(ResolvedTts settings) {
        String key = VoiceConfig.ttsCacheKey(settings);
        synchronized (LOCK) {
            if (cachedEngine != null && key.equals(cachedKey)) {
                return cachedEngine;
            }
            closeCachedLocked();
            SpeechEngine built;
            if (settings.local()) {
                VoiceModel model = VoiceModels.byId(settings.voice())
                        .orElseThrow(
                                () -> new UserFacingException(UserMessage.of("friendai.voice.tts.error.no_voice")));
                if (!models().isInstalled(model)) {
                    throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.no_voice"));
                }
                // Runs inline on the speech worker, which is already off the client thread.
                built = new LocalTtsEngine(model, models().dir(model), settings.speed(), Runnable::run);
            } else {
                built = new CloudTtsEngine(settings, TTS);
            }
            cachedEngine = built;
            cachedKey = key;
            return built;
        }
    }

    private static void closeCachedLocked() {
        if (cachedEngine != null) {
            cachedEngine.close();
            cachedEngine = null;
            cachedKey = null;
        }
    }

    private static void toastOnce(UserMessage message, int gen, ClientSessionId expectedSession) {
        if (VoiceErrors.TRY_AGAIN.equals(message.key())) {
            Minecraft.getInstance().execute(() -> {
                if (!isCurrent(gen, expectedSession)) return;
                var kind = VoiceState.current().kind();
                if (kind != VoiceState.Kind.RECORDING && kind != VoiceState.Kind.TRANSCRIBING) {
                    VoiceState.set(VoiceState.Kind.ERROR, message);
                }
            });
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            if (message.key().equals(lastToastKey) && now - lastToastAt < ERROR_TOAST_INTERVAL_MS) {
                return;
            }
            lastToastKey = message.key();
            lastToastAt = now;
        }
        Minecraft.getInstance().execute(() -> {
            if (isCurrent(gen, expectedSession)) ClientToasts.show(Components.of(message));
        });
    }

    private static ClientSessionId currentSession() {
        synchronized (LOCK) {
            return sessionId;
        }
    }

    private static boolean isCurrentSession(ClientSessionId expectedSession) {
        synchronized (LOCK) {
            return expectedSession != null && expectedSession.equals(sessionId) && !closed;
        }
    }

    private static boolean isCurrent(int expectedGeneration, ClientSessionId expectedSession) {
        synchronized (LOCK) {
            return isCurrentLocked(expectedGeneration, expectedSession);
        }
    }

    private static boolean isCurrentLocked(int expectedGeneration, ClientSessionId expectedSession) {
        return expectedGeneration == generation
                && !closed
                && !externalPlaybackActive
                && java.util.Objects.equals(expectedSession, sessionId);
    }

    static boolean allowsLocalPlayback() {
        synchronized (LOCK) {
            return !closed && !externalPlaybackActive;
        }
    }

    private static ClientConfig.TtsSection section() {
        ClientConfig config = FriendaiClient.clientConfig();
        return config == null || config.voice == null ? null : config.voice.tts;
    }

    private static void reportIncompleteStream() {
        if (currentStreamId >= 0 && STREAM.incomplete(currentStreamId)) {
            ClientToasts.show(Components.of(UserMessage.of("friendai.voice.stream_incomplete")));
        }
        currentStreamId = -1;
    }

    private static boolean streamReplies() {
        ClientConfig config = FriendaiClient.clientConfig();
        return config == null || config.voice == null || config.voice.streamReplies;
    }

    private static Plan resolve(ClientConfig.TtsSection cfg, boolean spatial, UUID companionId, int range) {
        return new Plan(
                VoiceConfig.resolveTts(
                        cfg, Minecraft.getInstance().getLanguageManager().getSelected(), System::getenv),
                cfg.volume,
                cfg.outputDevice,
                cfg.playback,
                spatial,
                companionId,
                range);
    }
}
