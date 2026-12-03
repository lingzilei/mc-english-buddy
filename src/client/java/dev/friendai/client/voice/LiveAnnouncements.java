package dev.friendai.client.voice;

import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Speaks the sentence the Live bridge puts in its status {@code announcement}: a quiet reminder while Live still holds
 * the audio, and a closing notice once the game has its own speech back. Only {@code final} and {@code text} decide
 * what happens; {@code kind} is logged, so a kind the bridge adds later is spoken the same way.
 *
 * <p>The bridge numbers announcements upwards and never reuses a number while it runs, so each number is spoken at most
 * once. This object lives as long as the client, so a restarted game starts from nothing. A number below the last one
 * handled can only come from a restarted bridge, and it starts the count again.
 */
final class LiveAnnouncements {
    private static final Logger LOGGER = LoggerFactory.getLogger(LiveAnnouncements.class);

    /** The game's speech output; {@code duringLive} plays the sentence although Live holds the audio output. */
    @FunctionalInterface
    interface Voice {
        void speak(String text, boolean duringLive);
    }

    private record Announcement(long sequence, String kind, String text, boolean afterRelease, long remainingMillis) {}

    private final Voice voice;
    private long lastSequence;
    private String lastRejected;
    private Announcement waiting;
    private long waitUntil;

    LiveAnnouncements(Voice voice) {
        this.voice = voice;
    }

    /**
     * Reads one valid bridge status. A closing notice waits for {@link #tick}; a reminder is spoken now, past Live's
     * hold on the audio, while the game still wants the session. A malformed announcement is logged and ignored so it
     * cannot end Live.
     */
    void offer(JsonObject status, long now, boolean liveWanted, boolean audioHeld) {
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
            tick(now, audioHeld);
        } else if (liveWanted) {
            voice.speak(next.text(), true);
        } else {
            LOGGER.info("Live announcement {} not spoken: the game already closed Live", next.sequence());
        }
    }

    /** Speaks a waiting closing notice once the game has its audio back, or drops it when the bridge stops showing it. */
    void tick(long now, boolean audioHeld) {
        if (waiting == null) return;
        if (now - waitUntil >= 0) {
            LOGGER.info("Live announcement {} not spoken: the microphone was not released in time", waiting.sequence());
            waiting = null;
        } else if (!audioHeld) {
            Announcement due = waiting;
            waiting = null;
            voice.speak(due.text(), false);
        }
    }

    /** A new Live request makes an earlier closing notice obsolete. */
    void cancelWaiting() {
        waiting = null;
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
