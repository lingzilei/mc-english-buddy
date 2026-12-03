package dev.friendai.client.voice;

import com.google.gson.JsonObject;
import dev.friendai.client.tts.SpeechRuntime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Speaks the sentence the Live bridge puts in its status {@code announcement}: a quiet reminder while Live still holds
 * the audio, and a closing notice once the bridge confirms microphone release. Only {@code final} and {@code text} decide
 * what happens; {@code kind} is logged, so a kind the bridge adds later is spoken the same way.
 *
 * <p>The bridge numbers announcements upwards and never reuses a number while it runs, so each number is spoken at most
 * once. This object lives as long as the client, so a restarted game starts from nothing. A number below the last one
 * handled can only come from a restarted bridge, and it starts the count again.
 *
 * <p>Each spoken announcement carries its number into the speech queue, and the moments it actually starts and stops
 * being heard go back to the bridge by that number, so the bridge can tell its own sentence apart from the child.
 */
final class LiveAnnouncements {
    private static final Logger LOGGER = LoggerFactory.getLogger(LiveAnnouncements.class);

    /**
     * The game's speech output; {@code duringLive} plays the sentence although Live holds the audio output, and
     * {@code playback} hears when the sentence is actually heard.
     */
    @FunctionalInterface
    interface Voice {
        void speak(String text, boolean duringLive, SpeechRuntime.PlaybackListener playback);
    }

    /** Where an announcement's actual playback goes, by its bridge number; it must return at once. */
    @FunctionalInterface
    interface PlaybackReport {
        void playing(long sequence, boolean playing);
    }

    private record Announcement(long sequence, String kind, String text, boolean afterRelease, long remainingMillis) {}

    private final Voice voice;
    private final PlaybackReport report;
    private long lastSequence;
    private String lastRejected;
    private Announcement waiting;
    private long waitUntil;

    LiveAnnouncements(Voice voice, PlaybackReport report) {
        this.voice = voice;
        this.report = report;
    }

    /**
     * Reads one valid bridge status. The caller separately confirms microphone release for any closing notice.
     * A reminder can speak while Live owns the audio. A malformed announcement cannot end Live.
     */
    void offer(JsonObject status, long now, boolean live) {
        Announcement next;
        try {
            next = read(status);
        } catch (IllegalArgumentException | IllegalStateException | ArithmeticException invalid) {
            String raw = String.valueOf(status.get("announcement"));
            if (!raw.equals(lastRejected))
                LOGGER.warn("Ignoring a malformed Live announcement: {}", invalid.getMessage());
            lastRejected = raw;
            return;
        }
        if (next == null || next.sequence() == lastSequence) return;
        if (next.sequence() < lastSequence) {
            LOGGER.info("Live announcement numbers restarted at {}; the bridge was restarted", next.sequence());
        }
        lastSequence = next.sequence();
        LOGGER.info("Live announcement {} ({}, final={})", next.sequence(), next.kind(), next.afterRelease());
        if (next.afterRelease()) {
            waiting = next;
            waitUntil = now + next.remainingMillis();
        } else if (live) {
            say(next, true);
        } else {
            LOGGER.info("Live announcement {} not spoken: the game already closed Live", next.sequence());
        }
    }

    void microphoneReleased(long now) {
        expire(now);
        if (waiting != null) {
            Announcement due = waiting;
            waiting = null;
            say(due, false);
        }
    }

    void expire(long now) {
        if (waiting != null && now - waitUntil >= 0) {
            dropWaiting("the microphone was not released in time");
        }
    }

    /** A new Live request makes an earlier closing notice obsolete. */
    void cancelWaiting() {
        waiting = null;
    }

    /**
     * Drops a waiting closing notice because the bridge's own release signal can no longer arrive. Only a bridge status
     * that reports the microphone released may let a notice speak; the client's local fallback after lost contact does
     * not count, since the browser may still hold the microphone and would hear the notice as the child.
     */
    void dropWaiting(String reason) {
        if (waiting == null) return;
        LOGGER.info("Live announcement {} not spoken: {}", waiting.sequence(), reason);
        waiting = null;
    }

    private void say(Announcement announcement, boolean duringLive) {
        long sequence = announcement.sequence();
        voice.speak(announcement.text(), duringLive, playing -> report.playing(sequence, playing));
    }

    private static Announcement read(JsonObject status) {
        var value = status.get("announcement");
        if (value == null || value.isJsonNull()) return null;
        if (!value.isJsonObject()) throw new IllegalArgumentException("announcement is not an object");
        JsonObject announcement = value.getAsJsonObject();
        long sequence = requiredWhole(announcement, "sequence");
        if (sequence <= 0) throw new IllegalArgumentException("announcement sequence is not positive");
        String text = LiveBridgeClient.requiredString(announcement, "text").strip();
        if (text.isEmpty()) throw new IllegalArgumentException("announcement text is blank");
        var last = announcement.get("final");
        if (last == null
                || !last.isJsonPrimitive()
                || !last.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException("announcement final is not a boolean");
        }
        long remaining = requiredWhole(announcement, "remaining_ms");
        if (remaining < 0) throw new IllegalArgumentException("announcement remaining_ms is negative");
        return new Announcement(
                sequence, LiveBridgeClient.requiredString(announcement, "kind"), text, last.getAsBoolean(), remaining);
    }

    private static long requiredWhole(JsonObject object, String name) {
        var value = object.get(name);
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("announcement " + name + " is not a number");
        }
        return value.getAsBigDecimal().longValueExact();
    }
}
