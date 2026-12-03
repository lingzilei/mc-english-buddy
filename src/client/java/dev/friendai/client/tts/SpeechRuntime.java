package dev.friendai.client.tts;

import dev.friendai.agent.llm.stream.SpeechStreamBuffer;
import dev.friendai.client.FriendaiClient;
import dev.friendai.client.audio.LocalTtsEngine;
import dev.friendai.client.audio.VoiceModelManager;
import dev.friendai.client.ui.ClientToasts;
import dev.friendai.client.voice.SpeechCaption;
import dev.friendai.client.voice.VoiceRuntime;
import dev.friendai.client.voice.VoiceState;
import dev.friendai.common.Components;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.social.Mood;
import dev.friendai.features.social.MoodModel;
import dev.friendai.features.speech.ResolvedTts;
import dev.friendai.features.speech.SpatialAudio;
import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.features.speech.VoiceReadiness;
import dev.friendai.features.speech.tts.PlaybackGate;
import dev.friendai.features.speech.tts.SpeechEngine;
import dev.friendai.features.speech.tts.SpeechGate;
import dev.friendai.features.speech.tts.SpeechText;
import dev.friendai.features.speech.tts.SpeechText.Segment;
import dev.friendai.features.speech.tts.TtsClip;
import dev.friendai.features.speech.tts.VoiceModel;
import dev.friendai.features.speech.tts.VoiceModels;
import dev.friendai.foundation.concurrent.CancelLink;
import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.foundation.speech.SpeechUtterance;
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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The client's speech output plays replies in order and overlaps speech with one queued synthesis.
 * The render thread resolves settings, enqueues text and updates the spatial snapshot.
 * Spatial replies sample the world on the client tick and the worker reads the volatile mix snapshot.
 */
public final class SpeechRuntime {
    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/tts");

    private static final Object LOCK = new Object();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "friendai-tts");
        thread.setDaemon(true);
        return thread;
    });
    private static final ExecutorService SYNTHESIS = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "friendai-tts-synthesis");
        thread.setDaemon(true);
        return thread;
    });
    private static final HttpClient HTTP =
            HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();
    private static final TtsClient TTS =
            TtsClient.withBuiltins(new VoiceHttp(HTTP, Duration.ofSeconds(20)), FriendaiClient::logSpeechUsage);
    private static final SpeechOutput OUTPUT = new SpeechOutput();

    private static final SpeechPrefetch<Chunk> QUEUE = new SpeechPrefetch<>(SpeechRuntime::submitSynthesis);
    private static boolean draining;
    private static int generation;
    private static SpeechEngine cachedEngine;
    private static String cachedKey;
    private static final SpeechErrorNotice ERROR_NOTICE = new SpeechErrorNotice();
    private static volatile Plan currentPlan;
    private static volatile SpatialAudio.Mix sourceMix;
    private static ClientSessionId sessionId;
    private static boolean externalPlaybackActive;
    private static boolean liveRemindersAllowed;
    private static boolean closed;
    private static final SpeechStreamBuffer STREAM = new SpeechStreamBuffer();
    private static long streamSession = -1;
    private static long currentStreamId = -1;
    private static final List<SpeechStreamBuffer.Sentence> deferredSpeech = new ArrayList<>();
    private static final MoodModel SPEAKING_MOOD = new MoodModel();
    private static volatile UUID speakingEntity;
    /** The utterance whose audio is reaching the device now, until its last clip ends or playback stops. */
    private static Audible audible;

    private SpeechRuntime() {}

    /**
     * Hears when an utterance can actually be heard: {@code true} once its first clip reaches the audio device and
     * {@code false} once its last clip ends or playback cuts it off. An utterance that never sounded reports nothing.
     * It runs under the speech lock on the playback worker or the client thread, so it must return at once.
     */
    @FunctionalInterface
    public interface PlaybackListener {
        void playing(boolean playing);
    }

    /** One utterance's audible span, shared by its clips; {@code started} keeps a later clip from starting it again. */
    static final class Audible {
        private final PlaybackListener listener;
        private boolean started;

        private Audible(PlaybackListener listener) {
            this.listener = listener;
        }
    }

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
            int range,
            boolean directOwner,
            double minimumLevel,
            int captionLingerMillis,
            int captionFadeMillis,
            SpatialAudio.Mix initialMix) {}

    /**
     * One clip; the plan travels with it so a newer reply cannot repoint older chunks. A clip {@code duringExternal}
     * plays even though the Live bridge holds the audio output. {@code audible} is null unless someone listens for
     * when the utterance is heard.
     */
    record Chunk(Segment segment, Plan plan, ClientSessionId sessionId, boolean duringExternal, Audible audible) {
        Chunk(Segment segment, Plan plan, ClientSessionId sessionId) {
            this(segment, plan, sessionId, false, null);
        }
    }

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
        speakCentered(text, false, null);
    }

    /** Queues a sentence for speech and tells {@code playback} when it is actually heard. Called on the client thread. */
    public static void speak(String text, PlaybackListener playback) {
        speakCentered(text, false, playback);
    }

    /**
     * Speaks a Live bridge announcement while the bridge holds the audio output, in the current voice. It opens no
     * microphone and shows no subtitle: the bridge captions it. Leaving Live cancels any unfinished reminder.
     * {@code playback} hears when it is actually heard.
     */
    public static void speakDuringExternalPlayback(String text, PlaybackListener playback) {
        speakCentered(text, true, playback);
    }

    private static void speakCentered(String text, boolean duringExternal, PlaybackListener playback) {
        if (!duringExternal && !allowsLocalPlayback()) return;
        ClientConfig.TtsSection cfg = section();
        if (cfg == null || !cfg.enabled) return;
        speakCentered(
                text,
                duringExternal,
                cfg,
                Minecraft.getInstance().getLanguageManager().getSelected(),
                playback);
    }

    static void speakCentered(
            String text,
            boolean duringExternal,
            ClientConfig.TtsSection cfg,
            String gameLanguage,
            PlaybackListener playback) {
        List<String> chunks = SpeechText.cleanAndSplit(text, cfg.maxChars);
        if (chunks.isEmpty()) {
            return;
        }
        Plan plan = resolve(cfg, gameLanguage, false, null, 0, false, SpatialAudio.CENTER);
        ClientSessionId session = currentSession();
        Audible audible = playback == null ? null : new Audible(playback);
        enqueue(
                chunks.stream()
                        .map(textChunk -> List.of(
                                new Chunk(new Segment(textChunk, null), plan, session, duringExternal, audible)))
                        .toList(),
                session,
                duringExternal);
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
        Plan plan = resolve(cfg, false, null, 0, false, SpatialAudio.CENTER);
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
                SpeechPrefetch.Work<Chunk> work;
                synchronized (LOCK) {
                    if (!isCurrentLocked(gen, expectedSession)) return;
                    work = QUEUE.begin(new Chunk(new Segment(sample, null), plan, expectedSession));
                }
                playOne(work, gen, permit, false);
                if (isCurrent(gen, expectedSession)) {
                    Minecraft.getInstance().execute(() -> {
                        if (isCurrent(gen, expectedSession)) {
                            ClientToasts.show(Component.translatable("friendai.config.voice.tts.test_result"));
                        }
                    });
                }
            } catch (CancellationException stopped) {
                // Stopping a preview is intentional.
            } catch (UserFacingException e) {
                UserMessage message = e.userMessage();
                if (isCurrent(gen, expectedSession)) {
                    Minecraft.getInstance().execute(() -> {
                        if (isCurrent(gen, expectedSession)) ClientToasts.show(Components.of(message));
                    });
                }
            } catch (RuntimeException e) {
                LOGGER.warn("Speech test failed: {}", e.getClass().getSimpleName());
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
        if (currentPlan != null) {
            return true;
        }
        synchronized (LOCK) {
            return QUEUE.hasQueued() || QUEUE.isSynthesizing();
        }
    }

    /** Called on the client thread. A closing Live request can still hold the microphone, but its reminders must stop. */
    public static void setLivePlaybackState(boolean audioHeld, boolean live) {
        synchronized (LOCK) {
            if (closed || sessionId == null || (externalPlaybackActive == audioHeld && liveRemindersAllowed == live))
                return;
            externalPlaybackActive = audioHeld;
            liveRemindersAllowed = live;
            stopPlaybackLocked();
        }
        resetStream();
    }

    /** Drops what is queued and cuts off what is playing. */
    public static void stop() {
        synchronized (LOCK) {
            stopPlaybackLocked();
        }
        resetStream();
    }

    private static void stopPlaybackLocked() {
        generation++;
        endAudibleLocked();
        QUEUE.clear();
        sourceMix = null;
        currentPlan = null;
        speakingEntity = null;
        SpeechCaption.clear();
        OUTPUT.stop();
    }

    private static void resetStream() {
        reportIncompleteStream();
        STREAM.invalidate();
        streamSession = -1;
        deferredSpeech.clear();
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
            SYNTHESIS.execute(closing::close);
        }
    }

    public static void onConnect(ClientSessionId connectedSession) {
        synchronized (LOCK) {
            if (closed) return;
            sessionId = connectedSession;
            externalPlaybackActive = false;
            liveRemindersAllowed = false;
            stopPlaybackLocked();
        }
    }

    public static void onDisconnect(ClientSessionId disconnectedSession) {
        synchronized (LOCK) {
            if (!disconnectedSession.equals(sessionId)) return;
            sessionId = null;
            externalPlaybackActive = false;
            liveRemindersAllowed = false;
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
            liveRemindersAllowed = false;
        }
        invalidate();
        OUTPUT.close();
        SYNTHESIS.shutdown();
        WORKER.shutdown();
        try {
            WORKER.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Tests stand in for the audio device here, without a sound card; null restores the real one. */
    static void useDeviceForTests(SpeechBackend device) {
        OUTPUT.useDeviceForTests(device);
    }

    /** A speech packet from the server, on the client thread, tied to its originating connection. */
    public static void onCompanionSpeech(ClientSessionId expectedSession, CompanionSpeechView payload) {
        speak(
                List.of(new SpeechUtterance(payload.text(), payload.emotions())),
                payload.addressee(),
                payload.companionId(),
                payload.audibleRange(),
                payload.privateOwner(),
                payload.chineseHints(),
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
                payload.streamId(),
                payload.sessionId(),
                payload.sequence(),
                payload.text(),
                payload.last(),
                payload.emotions()));
        deliverStreamSpeech(
                result.ready(),
                streamReplies(),
                deferredSpeech,
                sentences -> speak(
                        sentences.stream()
                                .map(sentence -> new SpeechUtterance(sentence.text(), sentence.emotions()))
                                .toList(),
                        payload.addressee(),
                        payload.companionId(),
                        payload.audibleRange(),
                        payload.privateOwner(),
                        payload.chineseHints(),
                        expectedSession));
    }

    static void deliverStreamSpeech(
            List<SpeechStreamBuffer.Sentence> ready,
            boolean streaming,
            List<SpeechStreamBuffer.Sentence> deferred,
            Consumer<List<SpeechStreamBuffer.Sentence>> deliver) {
        if (streaming) {
            List<SpeechStreamBuffer.Sentence> speakable = ready.stream()
                    .filter(sentence -> !sentence.text().isBlank())
                    .toList();
            if (!speakable.isEmpty()) deliver.accept(speakable);
            return;
        }
        for (SpeechStreamBuffer.Sentence sentence : ready) {
            if (!sentence.text().isBlank()) deferred.add(sentence);
            if (sentence.last()) {
                if (!deferred.isEmpty()) deliver.accept(List.copyOf(deferred));
                deferred.clear();
            }
        }
    }

    private static void speak(
            List<SpeechUtterance> replies,
            UUID addressee,
            UUID companionId,
            int audibleRange,
            boolean directOwner,
            boolean chineseHints,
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
        boolean ownerReply = directOwner && addressee.equals(minecraft.player.getUUID());
        Entity source = cfg.spatial ? minecraft.level.getEntity(companionId) : null;
        if (cfg.spatial && !ownerReply && !(source instanceof CompanionEntity)) return;
        int range = ownerReply ? cfg.spatialRange : Math.max(1, audibleRange);
        SpatialAudio.Mix initial =
                source instanceof CompanionEntity companion && !companion.isDeadOrDying() && !companion.isRemoved()
                        ? mixFor(minecraft.player, source, range, ownerReply ? cfg.spatialMinVolume : 0.0)
                        : null;
        Plan plan = resolve(cfg, cfg.spatial, companionId, range, ownerReply, initial);
        List<List<Chunk>> batches = replies.stream()
                .flatMap(reply ->
                        SpeechText.cleanAndSplit(reply, cfg.maxChars, chineseHints, cfg.speechEmotions).stream())
                .map(utterance -> SpeechText.splitByEmotion(utterance).stream()
                        .map(segment -> new Chunk(segment, plan, expectedSession))
                        .toList())
                .toList();
        if (!batches.isEmpty()) enqueue(batches, expectedSession, false);
    }

    /**
     * Samples the positional source while a clip is being prepared or played. Runs on the client thread;
     * the playback worker only reads the volatile {@link #sourceMix} snapshot this writes.
     */
    public static void tick() {
        Plan plan = currentPlan;
        if (plan == null || plan.companionId() == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        Entity entity = minecraft.level.getEntity(plan.companionId());
        if (entity instanceof CompanionEntity source && !source.isDeadOrDying() && !source.isRemoved()) {
            if (plan.spatial()) updateMix(plan, mixFor(minecraft.player, source, plan.range(), plan.minimumLevel()));
        } else if (plan.directOwner()) {
            updateMix(plan, null);
        } else if (currentPlan == plan) {
            stop();
        }
    }

    private static void updateMix(Plan plan, SpatialAudio.Mix current) {
        synchronized (LOCK) {
            if (currentPlan == plan) sourceMix = current;
        }
    }

    private static void enqueue(List<List<Chunk>> batches, ClientSessionId expectedSession, boolean duringExternal) {
        synchronized (LOCK) {
            if (closed
                    || !playbackAllowedLocked(duringExternal)
                    || expectedSession == null
                    || !expectedSession.equals(sessionId)) {
                return;
            }
            QUEUE.addAll(batches);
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
                SpeechPrefetch.Work<Chunk> work;
                int gen;
                PlaybackGate.Permit permit;
                synchronized (LOCK) {
                    work = QUEUE.poll();
                    // Whatever plays next, or nothing at all, an utterance not continued by it has gone quiet.
                    if (work == null || work.item().audible() != audible) endAudibleLocked();
                    if (work == null) return;
                    gen = generation;
                    // The permit is taken before synthesis; a stop invalidates it before the device opens.
                    permit = OUTPUT.permit();
                }
                Chunk chunk = work.item();
                try {
                    playOne(work, gen, permit, true);
                } catch (UserFacingException e) {
                    synchronized (LOCK) {
                        if (!isCurrentLocked(gen, chunk)) continue;
                        QUEUE.clear();
                    }
                    toastOnce(e.userMessage(), gen, chunk.sessionId());
                } catch (RuntimeException e) {
                    synchronized (LOCK) {
                        if (!isCurrentLocked(gen, chunk)) continue;
                        QUEUE.clear();
                    }
                    LOGGER.warn("Speech failed: {}", e.getClass().getSimpleName());
                    toastOnce(UserMessage.of("friendai.voice.tts.error.failed"), gen, chunk.sessionId());
                }
            }
        } finally {
            boolean resubmit;
            synchronized (LOCK) {
                resubmit = QUEUE.hasQueued();
                if (!resubmit) {
                    draining = false;
                }
            }
            if (resubmit) {
                WORKER.execute(SpeechRuntime::drain);
            }
        }
    }

    private static CompletableFuture<TtsClip> submitSynthesis(Chunk chunk) {
        CompletableFuture<TtsClip> result = new CompletableFuture<>();
        SYNTHESIS.execute(() -> {
            if (result.isDone()) return;
            try {
                CompletableFuture<TtsClip> synthesis = synthesize(chunk);
                CancelLink.link(result, synthesis);
                synthesis.whenComplete((clip, error) -> {
                    if (error == null) result.complete(clip);
                    else result.completeExceptionally(error);
                });
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    private static CompletableFuture<TtsClip> synthesize(Chunk chunk) {
        ResolvedTts settings = chunk.plan().settings();
        boolean installed = true;
        if (settings.local()) {
            VoiceModel model = VoiceModels.byId(settings.voice())
                    .orElseThrow(() -> new UserFacingException(UserMessage.of("friendai.voice.tts.error.no_voice")));
            installed = models().isInstalled(model);
        }
        UserMessage readiness = VoiceReadiness.tts(settings, installed);
        if (readiness != null) throw new UserFacingException(readiness);
        SpeechEngine engine = engine(settings);
        return engine.synthesize(chunk.segment().text(), chunk.segment().emotion());
    }

    private static void playOne(
            SpeechPrefetch.Work<Chunk> work, int gen, PlaybackGate.Permit permit, boolean prefetch) {
        Chunk chunk = work.item();
        Plan plan = chunk.plan();
        if (plan.directOwner() && plan.spatial()) {
            synchronized (LOCK) {
                if (!isCurrentLocked(gen, chunk)) return;
                // Keep the mix current if the player moves while the direct reply is synthesized.
                sourceMix = plan.initialMix();
                currentPlan = plan;
            }
        }
        try {
            TtsClip clip = awaitClip(work);
            synchronized (LOCK) {
                if (!isCurrentLocked(gen, chunk)) return;
                if (currentPlan != plan) {
                    sourceMix = plan.initialMix();
                    currentPlan = plan;
                }
                QUEUE.playing(work, prefetch);
            }
            // The bridge captions its own announcements; a second subtitle would repeat it.
            SpeechCaption caption = chunk.duringExternal()
                    ? null
                    : new SpeechCaption(chunk.segment().text(), plan.captionLingerMillis(), plan.captionFadeMillis());
            try {
                OUTPUT.play(
                        clip,
                        plan.backend(),
                        plan.directOwner(),
                        new SpeechBackend.Request(
                                plan.volume(),
                                plan.device(),
                                plan.spatial() ? () -> sourceMix : null,
                                plan.companionId(),
                                plan.range(),
                                () -> {
                                    synchronized (LOCK) {
                                        if (!isCurrentLocked(gen, chunk)) return;
                                        if (caption != null) caption.started();
                                        startAudibleLocked(chunk.audible());
                                    }
                                    updateSpeakingMood(chunk, gen, true);
                                }),
                        permit);
            } finally {
                if (caption != null) caption.finished();
                updateSpeakingMood(chunk, gen, false);
            }
        } finally {
            synchronized (LOCK) {
                QUEUE.finished();
                currentPlan = null;
                sourceMix = null;
            }
        }
    }

    private static void startAudibleLocked(Audible next) {
        if (next == null || next.started) return;
        next.started = true;
        audible = next;
        next.listener.playing(true);
    }

    private static void endAudibleLocked() {
        Audible ended = audible;
        if (ended == null) return;
        audible = null;
        ended.listener.playing(false);
    }

    private static TtsClip awaitClip(SpeechPrefetch.Work<Chunk> work) {
        try {
            return work.clip().join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof UserFacingException userFacing) throw userFacing;
            throw e;
        }
    }

    private static void updateSpeakingMood(Chunk chunk, int gen, boolean playing) {
        if (chunk.segment().emotion() == null || chunk.plan().companionId() == null) return;
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.execute(() -> {
            if (minecraft.level == null || !isCurrent(gen, chunk.sessionId())) return;
            if (playing) {
                SPEAKING_MOOD.speechStarted(chunk.segment().emotion());
                speakingEntity = chunk.plan().companionId();
            } else {
                SPEAKING_MOOD.speechEnded();
                speakingEntity = null;
            }
        });
    }

    /** The listener's speech mark for the active clip, or null between clips. */
    public static Mood speakingMood(CompanionEntity companion) {
        if (!companion.getUUID().equals(speakingEntity)) return null;
        return SPEAKING_MOOD.speakingMood(companion.syncedMood());
    }

    private static SpatialAudio.Mix mixFor(Player player, Entity source, int range, double minimumLevel) {
        Vec3 ears = player.getEyePosition();
        Vec3 mouth = source.getEyePosition();
        return SpatialAudio.mix(
                ears.x, ears.y, ears.z, player.getYRot(), mouth.x, mouth.y, mouth.z, range, minimumLevel);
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
        Minecraft.getInstance().execute(() -> {
            if (!isCurrent(gen, expectedSession)) return;
            if (VoiceErrors.TRY_AGAIN.equals(message.key())) {
                var kind = VoiceState.current().kind();
                if (kind != VoiceState.Kind.RECORDING
                        && kind != VoiceState.Kind.TRANSCRIBING
                        && ERROR_NOTICE.admit(message, System.currentTimeMillis())) {
                    VoiceState.set(VoiceState.Kind.ERROR, message);
                }
            } else if (ERROR_NOTICE.admit(message, System.currentTimeMillis())) {
                ClientToasts.show(Components.of(message));
            }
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
        return isCurrentLocked(expectedGeneration, expectedSession, false);
    }

    private static boolean isCurrentLocked(int expectedGeneration, Chunk chunk) {
        return isCurrentLocked(expectedGeneration, chunk.sessionId(), chunk.duringExternal());
    }

    private static boolean isCurrentLocked(
            int expectedGeneration, ClientSessionId expectedSession, boolean duringExternal) {
        return expectedGeneration == generation
                && !closed
                && playbackAllowedLocked(duringExternal)
                && java.util.Objects.equals(expectedSession, sessionId);
    }

    private static boolean playbackAllowedLocked(boolean duringExternal) {
        return duringExternal ? liveRemindersAllowed : !externalPlaybackActive;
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

    private static Plan resolve(
            ClientConfig.TtsSection cfg,
            boolean spatial,
            UUID companionId,
            int range,
            boolean directOwner,
            SpatialAudio.Mix initialMix) {
        return resolve(
                cfg,
                Minecraft.getInstance().getLanguageManager().getSelected(),
                spatial,
                companionId,
                range,
                directOwner,
                initialMix);
    }

    private static Plan resolve(
            ClientConfig.TtsSection cfg,
            String gameLanguage,
            boolean spatial,
            UUID companionId,
            int range,
            boolean directOwner,
            SpatialAudio.Mix initialMix) {
        return new Plan(
                VoiceConfig.resolveTts(cfg, gameLanguage, System::getenv),
                cfg.volume,
                cfg.outputDevice,
                cfg.playback,
                spatial,
                companionId,
                range,
                directOwner,
                directOwner ? cfg.spatialMinVolume : 0.0,
                cfg.captionLingerMillis,
                cfg.captionFadeMillis,
                initialMix);
    }
}
