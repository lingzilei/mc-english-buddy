package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.client.tts.SpeechBackend;
import dev.friendai.client.tts.SpeechRuntime;
import dev.friendai.client.tts.SpeechRuntimeTestHooks;
import dev.friendai.features.speech.WavCodec;
import dev.friendai.features.speech.tts.PlaybackGate;
import dev.friendai.features.speech.tts.TtsClip;
import dev.friendai.foundation.session.ClientSessionId;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.testutil.MockHttpServer;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The real Live client and the real speech queue, with cloud synthesis from a loopback server, a loopback bridge, and
 * a stand-in for the sound card: the bridge hears when an announcement actually sounds. What a real speaker and
 * microphone do with the sound is checked by hand (see {@code MANUAL_CHECKLIST.md}).
 */
class LiveAnnouncementPlaybackTest {
    /** Two sentences of up to 30 characters each, so the reminder plays as two clips. */
    private static final String TWO_CLIPS = "Dots, are you still there? Say anything to keep talking.";

    private static final String ONE_CLIP = "Still there?";

    private record Moment(long sequence, boolean playing) {}

    /** Stands in for the sound card: each clip sounds at once and plays until the test lets it finish. */
    private static final class HeldDevice implements SpeechBackend {
        private final Semaphore finish = new Semaphore(0);
        private final AtomicInteger started = new AtomicInteger();
        private volatile boolean failNextBeforeSound;
        private volatile long lastFinishedNanos;

        @Override
        public boolean ready() {
            return true;
        }

        @Override
        public boolean play(TtsClip clip, Request request, PlaybackGate.Permit permit) {
            if (failNextBeforeSound) {
                failNextBeforeSound = false;
                throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.playback"));
            }
            started.incrementAndGet();
            request.onStarted().run();
            try {
                if (!finish.tryAcquire(10, TimeUnit.SECONDS)) throw new IllegalStateException("clip never finished");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            lastFinishedNanos = System.nanoTime();
            return true;
        }

        void finishClips(int count) {
            finish.release(count);
        }

        int started() {
            return started.get();
        }
    }

    private final MicCapture mic = new MicCapture();
    private final ClientSessionId session = ClientSessionId.create();
    private final HeldDevice device = new HeldDevice();
    private final MockHttpServer tts = new MockHttpServer();
    private final FakeLiveBridge bridge = new FakeLiveBridge();
    private final ClientConfig.TtsSection cfg = new ClientConfig.TtsSection();
    private long now;

    @BeforeEach
    void connect() {
        cfg.enabled = true;
        cfg.provider = "openai";
        cfg.maxChars = 30;
        var cloud = new ClientConfig.CloudSettings();
        cloud.apiKey = "test-key";
        cloud.baseUrl = tts.baseUrl() + "/v1";
        cfg.cloud.put(cfg.provider, cloud);
        SpeechRuntimeTestHooks.useDevice(device);
        SpeechRuntime.onConnect(session);
    }

    @AfterEach
    void disconnect() {
        device.finishClips(100);
        SpeechRuntime.onDisconnect(session);
        SpeechRuntimeTestHooks.useDevice(null);
        tts.close();
        bridge.close();
        mic.close();
        VoiceState.releaseLiveMicrophone();
        VoiceState.clearLiveDisconnect();
        VoiceState.set(VoiceState.Kind.IDLE, null);
    }

    @Test
    void reportsTheStartWhenTheFirstClipSoundsAndTheEndAfterTheLastClip() throws InterruptedException {
        speechClips(2);
        var client = liveClient();
        bridge.show(live(reminder(5, TWO_CLIPS)));
        pump(client, () -> device.started() == 1 && bridge.reports().size() == 1);
        assertEquals(List.of(new Moment(5, true)), moments());
        assertEquals("Bearer test-control-token", bridge.reports().getFirst().authorization());

        device.finishClips(1);
        pump(client, () -> device.started() == 2);
        settle(client);
        assertEquals(List.of(new Moment(5, true)), moments(), "the reminder is still sounding in its second clip");

        device.finishClips(1);
        pump(client, () -> bridge.reports().size() == 2);
        settle(client);
        assertEquals(List.of(new Moment(5, true), new Moment(5, false)), moments());
    }

    @Test
    void anAnnouncementThatNeverSoundedIsNotReported() throws InterruptedException {
        var client = liveClient();
        tts.enqueue(200, "{\"error\":\"not audio\"}");
        bridge.show(live(reminder(5, ONE_CLIP)));
        pump(client, () -> tts.requests().size() == 1 && !SpeechRuntime.isSpeaking());

        speechClips(1);
        device.failNextBeforeSound = true;
        bridge.show(live(reminder(6, ONE_CLIP)));
        pump(client, () -> tts.requests().size() == 2 && !SpeechRuntime.isSpeaking());

        speechClips(1);
        device.finishClips(1);
        bridge.show(live(reminder(7, ONE_CLIP)));
        pump(client, () -> bridge.reports().size() == 2);
        settle(client);
        assertEquals(List.of(new Moment(7, true), new Moment(7, false)), moments());
        assertEquals(1, device.started());
    }

    @Test
    void leavingLiveWhileAReminderSoundsReportsItsEndAtOnceAndOnlyOnce() throws InterruptedException {
        speechClips(2);
        var client = liveClient();
        bridge.show(live(reminder(8, TWO_CLIPS)));
        pump(client, () -> device.started() == 1 && bridge.reports().size() == 1);

        client.close();
        pump(client, () -> bridge.reports().size() == 2);
        assertEquals(List.of(new Moment(8, true), new Moment(8, false)), moments());

        device.finishClips(2);
        settle(client);
        assertEquals(1, device.started(), "the cut-off reminder's second clip never plays");
        assertEquals(2, bridge.reports().size(), "the cut-off clip finishing later reports nothing more");
    }

    @Test
    void reportsLeaveOneAtATimeAndASlowBridgeHoldsUpNeitherPlaybackNorTheGame() throws InterruptedException {
        speechClips(1);
        device.finishClips(1);
        bridge.answerReports(FakeLiveBridge.Reports.SLOW_FIRST);
        var client = liveClient();
        bridge.show(live(reminder(9, ONE_CLIP)));
        pump(client, () -> bridge.reports().size() == 2);

        assertEquals(List.of(new Moment(9, true), new Moment(9, false)), moments());
        long answered = bridge.firstReportAnsweredNanos();
        assertTrue(answered > 0, "the bridge answered the start");
        assertTrue(device.lastFinishedNanos < answered, "the clip played out while the start was still unanswered");
        assertTrue(bridge.reports().get(1).arrivedNanos() >= answered, "the end left after the start was answered");
        assertTrue(client.isLive());
    }

    @Test
    void reportsTheBridgeNeverAnswersHoldUpNeitherSpeechNorLaterReports() throws InterruptedException {
        speechClips(3);
        device.finishClips(3);
        bridge.answerReports(FakeLiveBridge.Reports.DROP);
        var client = liveClient();
        bridge.show(live(reminder(10, TWO_CLIPS)));
        pump(client, () -> device.started() == 2 && bridge.reports().size() == 2);

        bridge.show(live(reminder(11, ONE_CLIP)));
        pump(client, () -> device.started() == 3 && bridge.reports().size() == 4);
        assertEquals(
                List.of(new Moment(10, true), new Moment(10, false), new Moment(11, true), new Moment(11, false)),
                moments());
        assertTrue(client.isLive(), "lost reports do not end Live");
    }

    private LiveBridgeClient liveClient() throws InterruptedException {
        var client = new LiveBridgeClient(
                bridge.baseUri(),
                "test-control-token",
                mic,
                SpeechRuntime::setLivePlaybackState,
                () -> 600,
                (text, duringLive, playback) -> SpeechRuntimeTestHooks.speak(text, duringLive, playback, cfg));
        bridge.show(live("null"));
        client.open(now);
        pump(client, client::isLive);
        return client;
    }

    /** Polls the bridge the way the game's client tick does until the condition holds. */
    private void pump(LiveBridgeClient client, BooleanSupplier condition) throws InterruptedException {
        for (int step = 0; step < 500; step++) {
            client.tick(now);
            if (condition.getAsBoolean()) return;
            now += 100;
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "Timed out waiting for speech or the loopback bridge");
    }

    /** Keeps the game polling for a moment, long enough for a report that should not exist to arrive. */
    private void settle(LiveBridgeClient client) throws InterruptedException {
        for (int step = 0; step < 15; step++) {
            client.tick(now);
            now += 100;
            Thread.sleep(10);
        }
    }

    private void speechClips(int count) {
        for (int clip = 0; clip < count; clip++) tts.enqueue(200, WavCodec.encode(new byte[1600], 16_000));
    }

    private List<Moment> moments() {
        return bridge.reports().stream()
                .map(report -> new Moment(report.sequence(), report.playing()))
                .toList();
    }

    private static String live(String announcement) {
        return """
                {"phase":"live","requested":true,"generation":3,"mic_released":false,"announcement":%s}
                """.formatted(announcement);
    }

    private static String reminder(long sequence, String text) {
        return """
                {"sequence":%d,"kind":"quiet_reminder","text":"%s","final":false,"remaining_ms":18000}
                """.formatted(sequence, text);
    }
}
