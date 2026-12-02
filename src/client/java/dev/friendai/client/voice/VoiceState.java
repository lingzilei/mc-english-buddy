package dev.friendai.client.voice;

import dev.friendai.features.speech.TranscriptText;
import dev.friendai.foundation.text.UserMessage;

/** What the voice pipeline is doing, for the HUD. */
public final class VoiceState {
    public enum Kind {
        IDLE,
        /** Hands-free listening for the wake word; the microphone is open but nothing is being transcribed. */
        LISTENING,
        RECORDING,
        TRANSCRIBING,
        /** A recognized line reached the connection; the companion's answer follows on its own. */
        SENT,
        LIVE_CONNECTING,
        LIVE,
        ERROR
    }

    /** Longest recognition partial the HUD keeps; the recognizer caps before publishing, this is the display bound. */
    public static final int MAX_PARTIAL_CHARS = 240;

    /** @param partial current local recognition or Live caption; never a translation key or a turn */
    public record Snapshot(Kind kind, UserMessage message, long sinceMillis, String partial) {}

    private static volatile Snapshot current = new Snapshot(Kind.IDLE, null, System.currentTimeMillis(), null);

    // Kept separate so a press that resumes local capture on the same tick cannot overwrite the notice.
    private static volatile Snapshot liveDisconnect;

    private VoiceState() {}

    static void showLiveDisconnect() {
        liveDisconnect = new Snapshot(
                Kind.ERROR, UserMessage.of("friendai.voice.hud.live_disconnected"), System.currentTimeMillis(), null);
    }

    static void clearLiveDisconnect() {
        liveDisconnect = null;
    }

    static Snapshot liveDisconnect() {
        return liveDisconnect;
    }

    public static void set(Kind kind, UserMessage message) {
        current = new Snapshot(kind, message, System.currentTimeMillis(), null);
    }

    /**
     * Replaces the recognition text shown while recording. Stale or blank updates are ignored, and the text is
     * capped by code points so a long decode never grows the HUD without bound.
     */
    public static void setPartial(String partial) {
        Snapshot shown = current;
        if (shown.kind() != Kind.RECORDING) {
            return;
        }
        String capped = TranscriptText.cap(partial, MAX_PARTIAL_CHARS);
        if (capped.isEmpty() || capped.equals(shown.partial())) {
            return;
        }
        current = new Snapshot(Kind.RECORDING, null, shown.sinceMillis(), capped);
    }

    static void setLiveCaption(String caption) {
        Snapshot shown = current;
        if (shown.kind() != Kind.LIVE) {
            return;
        }
        String capped = TranscriptText.cap(caption, MAX_PARTIAL_CHARS);
        current = new Snapshot(Kind.LIVE, null, shown.sinceMillis(), capped.isBlank() ? null : capped);
    }

    public static Snapshot current() {
        return current;
    }
}
