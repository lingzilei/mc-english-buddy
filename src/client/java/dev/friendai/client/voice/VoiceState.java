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
        LIVE_STOPPING,
        LIVE,
        ERROR
    }

    /** Longest recognition partial the HUD keeps; the recognizer caps before publishing, this is the display bound. */
    public static final int MAX_PARTIAL_CHARS = 240;

    /** @param partial current local recognition or Live caption; never a translation key or a turn */
    public record Snapshot(
            Kind kind, UserMessage message, long sinceMillis, String partial, SpeechCaption.LiveChild childCaption) {
        public Snapshot(Kind kind, UserMessage message, long sinceMillis, String partial) {
            this(kind, message, sinceMillis, partial, null);
        }
    }

    private static volatile Snapshot current = new Snapshot(Kind.IDLE, null, System.currentTimeMillis(), null);

    private static volatile Snapshot liveMicrophone;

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
        if (!liveOwnsMicrophone()) current = new Snapshot(kind, message, System.currentTimeMillis(), null);
    }

    public static boolean liveOwnsMicrophone() {
        return liveMicrophone != null;
    }

    static void setLiveMicrophone(Kind kind, String caption, String childCaption, int captionFadeMillis) {
        Snapshot shown = liveMicrophone;
        long now = System.currentTimeMillis();
        if (shown == null) current = new Snapshot(Kind.IDLE, null, now, null);
        long since = shown != null && shown.kind() == kind ? shown.sinceMillis() : now;
        String capped = TranscriptText.cap(caption, MAX_PARTIAL_CHARS);
        SpeechCaption.LiveChild child = null;
        if (kind == Kind.LIVE) {
            String childText = TranscriptText.cap(childCaption, MAX_PARTIAL_CHARS);
            SpeechCaption.LiveChild previous = shown == null ? null : shown.childCaption();
            child = SpeechCaption.updateLiveChild(previous, childText, SpeechCaption.nowMillis(), captionFadeMillis);
        }
        liveMicrophone = new Snapshot(kind, null, since, capped.isBlank() ? null : capped, child);
    }

    static void releaseLiveMicrophone() {
        liveMicrophone = null;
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

    public static Snapshot current() {
        Snapshot live = liveMicrophone;
        return live == null ? current : live;
    }
}
