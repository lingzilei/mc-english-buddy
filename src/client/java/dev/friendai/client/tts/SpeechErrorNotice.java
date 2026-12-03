package dev.friendai.client.tts;

import dev.friendai.foundation.text.UserMessage;

/** Keeps repeated synthesis failures from constantly replacing the visible notice. */
final class SpeechErrorNotice {
    private static final long INTERVAL_MS = 10_000;

    private long lastAt;
    private String lastKey;

    boolean admit(UserMessage message, long now) {
        if (message.key().equals(lastKey) && now - lastAt < INTERVAL_MS) return false;
        lastKey = message.key();
        lastAt = now;
        return true;
    }
}
