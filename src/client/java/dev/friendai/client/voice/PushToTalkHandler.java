package dev.friendai.client.voice;

import com.mojang.blaze3d.platform.InputConstants;
import dev.friendai.FriendaiMod;
import dev.friendai.client.FriendaiClient;
import dev.friendai.client.tts.SpeechRuntime;
import dev.friendai.client.ui.ClientKeys;
import dev.friendai.features.speech.PcmConverter;
import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.features.speech.live.VoiceShortcut;
import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.server.net.VoiceTranscriptHandler;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

/** Hold the key to record, release to transcribe and send the text on. */
public final class PushToTalkHandler {
    private static final int MIN_RECORDING_BYTES = 9_600; // 0.3 s at 16 kHz, 16-bit mono

    private final MicCapture mic = VoiceRuntime.mic();
    private final Supplier<SpeechToText> stt;
    private final Supplier<ClientSessionId> session;
    private final VoiceSubmission.Sink onTranscript;
    private KeyMapping key;
    private boolean held;
    private boolean pressIgnored;
    private final LiveBridgeClient live = LiveBridgeClient.fromEnvironment();
    private final VoiceShortcut shortcut = new VoiceShortcut();
    private final LiveGameAlerts liveGameAlerts = new LiveGameAlerts();
    private final LiveGameContext liveGameContext = new LiveGameContext();
    private final LiveGameObservations liveGameObservations = new LiveGameObservations();
    private CompletableFuture<byte[]> micStopping = CompletableFuture.completedFuture(new byte[0]);
    private boolean waitingForLocal;
    private long liveSchedule;
    /** The capture generation this handler last started; a completion from an older one is dropped. */
    private int recording;

    /** Told true when push-to-talk takes the microphone and false when it lets go. */
    private Consumer<Boolean> captureHook = capturing -> {};

    private ClientSessionId recordingSession;
    private SpeechToText recordingRecognizer;
    private StreamingSpeechToText.StreamingSession recordingStream;
    /** The microphone capture this press owns; a release or a failed open may only touch this one. */
    private MicCapture.Capture recordingCapture;

    public PushToTalkHandler(
            Supplier<SpeechToText> stt, Supplier<ClientSessionId> session, VoiceSubmission.Sink onTranscript) {
        this.stt = stt;
        this.session = session;
        this.onTranscript = onTranscript;
    }

    /**
     * Hands-free listening stands down while the key is held: one microphone cannot serve two captures, and a
     * press is an explicit request that must win over the wake word.
     */
    public void onCapture(Consumer<Boolean> hook) {
        this.captureHook = Objects.requireNonNull(hook, "hook");
    }

    public void register() {
        key = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.friendai.push_to_talk", InputConstants.KEY_V, ClientKeys.category()));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        if (live != null) {
            ClientSendMessageEvents.CHAT.register(message -> {
                Minecraft client = Minecraft.getInstance();
                if (client.level != null && canUseLiveWorld(client))
                    liveGameObservations.onPlayerChat(client.level, message);
            });
            ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
                Minecraft client = Minecraft.getInstance();
                if (client.level != null && canUseLiveWorld(client)) {
                    liveGameObservations.onGameMessage(client.level, client.player, message, overlay);
                }
            });
        }
    }

    private void tick(Minecraft mc) {
        boolean down = key.isDown();
        if (live != null) {
            tickWithLive(mc, down);
            return;
        }
        if (down && !held) {
            held = true;
            onPressed(mc);
        } else if (!down && held) {
            held = false;
            onReleased(mc);
        }
    }

    private boolean canUseLive(Minecraft mc) {
        return canUseLiveWorld(mc) && mc.gui.screen() == null && mc.isWindowActive();
    }

    private boolean canUseLiveWorld(Minecraft mc) {
        return session.get() != null && mc.player != null && mc.hasSingleplayerServer();
    }

    private void tickWithLive(Minecraft mc, boolean down) {
        long now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
        boolean playable = canUseLive(mc);
        if (!playable) {
            VoiceState.clearLiveDisconnect();
            liveSchedule++;
            waitingForLocal = false;
            captureHook.accept(false);
        }
        switch (shortcut.tick(down, playable, live.engaged(), now)) {
            case START_LOCAL -> {
                liveSchedule++;
                if (live.audioMayStillBeActive()) waitingForLocal = true;
                else onPressed(mc);
            }
            case FINISH_LOCAL -> {
                if (!waitingForLocal) onReleased(mc);
                waitingForLocal = false;
            }
            case DISCARD_LOCAL -> {
                waitingForLocal = false;
                discardLocal();
                captureHook.accept(false);
            }
            case DISCARD_LOCAL_AND_OPEN_LIVE -> {
                waitingForLocal = false;
                long expectedSchedule = ++liveSchedule;
                discardLocal()
                        .whenComplete((audio, error) -> mc.execute(() -> {
                            if (expectedSchedule != liveSchedule) return;
                            liveSchedule++;
                            if (!canUseLive(mc)) {
                                captureHook.accept(false);
                                return;
                            }
                            if (error == null) {
                                SpeechRuntime.stop();
                                live.open(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
                            }
                            captureHook.accept(false);
                        }));
            }
            case CLOSE_LIVE -> {
                liveSchedule++;
                live.close();
            }
            case CLOSE_LIVE_AND_START_LOCAL -> {
                live.close();
                waitingForLocal = true;
            }
            case NONE -> {
                // Polling the bridge below does not capture or send speech.
            }
        }
        live.tick(now);
        boolean liveReady = playable && live.isLive();
        if (liveReady) live.takeSupervisor(now, request -> submitLiveTranscript(mc, request));
        String warning = liveGameAlerts.observe(mc.player, liveReady, now);
        if (warning != null) live.publishWarning(warning);
        liveGameContext.update(
                liveReady && mc.level != null && !mc.player.isSpectator(),
                now,
                () -> liveGameObservations.capture(mc.player, mc.level, now),
                live::publishGameContext);
        if (waitingForLocal && playable && down && !live.audioMayStillBeActive()) {
            waitingForLocal = false;
            onPressed(mc);
        }
    }

    private static void submitLiveTranscript(Minecraft mc, LiveSupervisorRequest request) {
        var server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) return;
        var playerId = mc.player.getUUID();
        server.execute(() -> {
            if (!request.leaseIsCurrent().getAsBoolean()) return;
            var player = server.getPlayerList().getPlayer(playerId);
            var runtime = ServerRuntimeRegistry.find(server);
            if (player == null || !server.isSingleplayerOwner(player.nameAndId()) || runtime.isEmpty()) {
                request.turn().fail("The owner is no longer connected to the local game.");
                return;
            }
            VoiceTranscriptHandler.handleDelegated(runtime.get(), player, request.text(), request.turn());
        });
    }

    private CompletableFuture<byte[]> discardLocal() {
        if (recordingStream != null) recordingStream.cancel();
        MicCapture.Capture capture = recordingCapture;
        recordingCapture = null;
        recordingSession = null;
        recordingRecognizer = null;
        recordingStream = null;
        pressIgnored = true;
        if (capture != null) {
            VoiceRuntime.nextCaptureGeneration();
            var stopped = mic.stop(capture);
            if (stopped != null) micStopping = stopped;
        }
        if (VoiceState.current().kind() == VoiceState.Kind.RECORDING) {
            VoiceState.set(VoiceState.Kind.IDLE, null);
        }
        return micStopping;
    }

    private void onPressed(Minecraft mc) {
        if (VoiceState.liveOwnsMicrophone()) return;
        // Never record the companion's own voice: a press cuts any reply off before the mic opens.
        SpeechRuntime.stop();
        captureHook.accept(true);
        ClientConfig.SttSection voice = FriendaiClient.clientConfig().voice.stt;
        pressIgnored = true;
        ClientSessionId sessionId = session.get();
        if (sessionId == null || mc.gui.screen() != null || mc.player == null || !voice.enabled) {
            return;
        }
        VoiceRuntime.SttStatus status = VoiceRuntime.sttStatus();
        if (!status.ready()) {
            VoiceState.set(VoiceState.Kind.ERROR, status.problem());
            return;
        }
        SpeechToText recognizer;
        try {
            recognizer = stt.get();
        } catch (RuntimeException e) {
            FriendaiMod.LOGGER.warn("Could not initialize speech recognition", e);
            VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_model"));
            return;
        }
        if (!recognizer.isReady()) {
            VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_model"));
            return;
        }
        java.util.concurrent.atomic.AtomicInteger generation = new java.util.concurrent.atomic.AtomicInteger();
        StreamingSpeechToText.StreamingSession stream = null;
        try {
            if (recognizer instanceof StreamingSpeechToText streaming && streaming.supportsStreaming()) {
                stream = streaming.startStreaming(
                        voice.language,
                        partial -> mc.execute(() -> {
                            int current = generation.get();
                            if (current != 0
                                    && recording == current
                                    && VoiceRuntime.isCurrentSession(sessionId)
                                    && VoiceState.current().kind() == VoiceState.Kind.RECORDING) {
                                VoiceState.setPartial(partial);
                            }
                        }));
            }
            MicCapture.Capture capture = startCapture(voice, stream);
            if (capture == null) {
                // Another capture owns the device; a press must not pretend it recorded.
                if (stream != null) {
                    stream.cancel();
                }
                VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_mic"));
                return;
            }
            // Only a real recording supersedes an in-flight transcript; a failed press keeps it.
            recording = VoiceRuntime.nextCaptureGeneration();
            generation.set(recording);
            recordingSession = sessionId;
            recordingRecognizer = recognizer;
            recordingStream = stream;
            recordingCapture = capture;
            pressIgnored = false;
            VoiceState.set(VoiceState.Kind.RECORDING, null);
            StreamingSpeechToText.StreamingSession pressed = stream;
            capture.opened().whenComplete((opened, error) -> {
                if (error != null) {
                    mc.execute(() -> onOpenFailed(mc, capture, pressed));
                }
            });
        } catch (Exception e) {
            FriendaiMod.LOGGER.warn("Could not open the microphone", e);
            if (stream != null) {
                stream.cancel();
            }
            VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_mic"));
        }
    }

    private MicCapture.Capture startCapture(
            ClientConfig.SttSection voice, StreamingSpeechToText.StreamingSession stream) {
        if (stream == null) {
            return mic.start(voice.inputDevice, voice.maxRecordSec);
        }
        return mic.start(voice.inputDevice, voice.maxRecordSec, stream::feed);
    }

    /** The device refused to open after the press: the press is spent and the HUD says why. */
    private void onOpenFailed(Minecraft mc, MicCapture.Capture capture, StreamingSpeechToText.StreamingSession stream) {
        if (recordingCapture != capture || pressIgnored) {
            return;
        }
        FriendaiMod.LOGGER.warn("Could not open the microphone");
        pressIgnored = true;
        recordingCapture = null;
        recordingSession = null;
        recordingRecognizer = null;
        recordingStream = null;
        if (stream != null) {
            stream.cancel();
        }
        mic.stop(capture);
        VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_mic"));
    }

    private void onReleased(Minecraft mc) {
        captureHook.accept(false);
        ClientSessionId sessionId = recordingSession;
        SpeechToText recognizer = recordingRecognizer;
        StreamingSpeechToText.StreamingSession stream = recordingStream;
        MicCapture.Capture capture = recordingCapture;
        recordingSession = null;
        recordingRecognizer = null;
        recordingStream = null;
        recordingCapture = null;
        if (pressIgnored || sessionId == null || !VoiceRuntime.isCurrentSession(sessionId) || capture == null) {
            if (stream != null) {
                stream.cancel();
            }
            mic.stop(capture);
            return;
        }
        // The device closes off this thread; the clip arrives once its reader has exited.
        java.util.concurrent.CompletableFuture<byte[]> stopping = mic.stop(capture);
        if (stopping != null) micStopping = stopping;
        if (stopping == null) {
            // A disconnect already ended this capture; nothing is owed to the HUD.
            if (stream != null) {
                stream.cancel();
            }
            return;
        }
        stopping.whenComplete((pcm, stopError) -> mc.execute(() -> {
            if (stopError != null || pcm == null) {
                if (stream != null) {
                    stream.cancel();
                }
                if (VoiceRuntime.isCurrentSession(sessionId)) {
                    VoiceState.set(VoiceState.Kind.ERROR, UserMessage.of("friendai.voice.error.no_mic"));
                }
                return;
            }
            finishRelease(mc, pcm, capture.failure(), sessionId, recognizer, stream);
        }));
    }

    private void finishRelease(
            Minecraft mc,
            byte[] pcm,
            RuntimeException captureFailure,
            ClientSessionId sessionId,
            SpeechToText recognizer,
            StreamingSpeechToText.StreamingSession stream) {
        if (!VoiceRuntime.isCurrentSession(sessionId)) {
            if (stream != null) {
                stream.cancel();
            }
            return;
        }
        if (captureFailure != null) {
            FriendaiMod.LOGGER.warn("Speech capture stopped early", captureFailure);
            if (stream != null) {
                stream.cancel();
            }
            VoiceState.set(VoiceState.Kind.ERROR, VoiceErrors.userMessage(captureFailure));
            return;
        }
        if (pcm.length < MIN_RECORDING_BYTES) {
            if (stream != null) {
                stream.cancel();
            }
            VoiceState.set(VoiceState.Kind.IDLE, null);
            return;
        }
        final int generation = recording;
        VoiceState.set(VoiceState.Kind.IDLE, null);
        // The place is taken now, when the recording ended, so a later press cannot overtake this clip even when its
        // recognition finishes first; a newer press only takes over the indicator.
        VoiceSubmission.Reservation reservation = onTranscript.reserve(sessionId, VoiceSubmission.Origin.PUSH_TO_TALK);
        if (reservation == null) {
            // The queue refused this line and told the owner; nothing will be transcribed.
            if (stream != null) {
                stream.cancel();
            }
            return;
        }
        VoiceState.set(VoiceState.Kind.TRANSCRIBING, null);
        String language = FriendaiClient.clientConfig().voice.stt.language;
        java.util.concurrent.CompletableFuture<String> transcript =
                stream != null ? stream.finish() : recognizer.transcribe(PcmConverter.toFloat(pcm), language);
        transcript.whenComplete((text, error) -> mc.execute(() -> {
            // Only clear the indicator this recognition owns; a newer press or a re-armed wake word keeps its own.
            boolean ownsIndicator =
                    recording == generation && VoiceState.current().kind() == VoiceState.Kind.TRANSCRIBING;
            if (ownsIndicator) {
                VoiceState.set(VoiceState.Kind.IDLE, null);
            }
            if (error != null) {
                FriendaiMod.LOGGER.warn("Speech recognition failed", error);
                reservation.settle(null);
                if (ownsIndicator && VoiceRuntime.isCurrentSession(sessionId)) {
                    VoiceState.set(VoiceState.Kind.ERROR, VoiceErrors.userMessage(error));
                }
                return;
            }
            reservation.settle(text);
        }));
    }

    /** Resets key and recording state when the owning connection closes. */
    public void onDisconnect(ClientSessionId sessionId) {
        if (live != null) {
            liveSchedule++;
            waitingForLocal = false;
            shortcut.reset(key != null && key.isDown());
            live.close();
            liveGameObservations.clearChat();
        }
        captureHook.accept(false);
        if (sessionId.equals(recordingSession) || recordingSession == null) {
            held = false;
            pressIgnored = true;
            recordingSession = null;
            recordingRecognizer = null;
            StreamingSpeechToText.StreamingSession stream = recordingStream;
            recordingStream = null;
            MicCapture.Capture capture = recordingCapture;
            recordingCapture = null;
            if (stream != null) {
                stream.cancel();
            }
            if (capture != null) {
                mic.stop(capture);
            } else {
                mic.stop();
            }
            VoiceState.set(VoiceState.Kind.IDLE, null);
        }
    }
}
