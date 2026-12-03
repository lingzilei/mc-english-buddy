package dev.friendai.client.tts;

import dev.friendai.infrastructure.config.ClientConfig;

/** Lets tests in other client packages drive the real speech queue without a running game or a sound card. */
public final class SpeechRuntimeTestHooks {
    private SpeechRuntimeTestHooks() {}

    /**
     * Queues a centred sentence the way the game's own speech calls do, with the settings given instead of read from
     * the running game. {@code duringLive} is the reminder path that plays while Live holds the audio output.
     */
    public static void speak(
            String text, boolean duringLive, SpeechRuntime.PlaybackListener playback, ClientConfig.TtsSection cfg) {
        SpeechRuntime.speakCentered(text, duringLive, cfg, "en_us", playback);
    }

    /** Replaces the audio device; null restores the real one. */
    public static void useDevice(SpeechBackend device) {
        SpeechRuntime.useDeviceForTests(device);
    }
}
