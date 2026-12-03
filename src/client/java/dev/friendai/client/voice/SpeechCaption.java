package dev.friendai.client.voice;

import java.util.concurrent.TimeUnit;

/**
 * One playback clip's subtitle. The playback worker publishes it when the audio backend starts. The HUD reads it
 * from then until the end of the linger, unless another clip starts or playback is stopped.
 */
public final class SpeechCaption {
    private static final long LINGER_MILLIS = 1_500;
    private static final long FADE_MILLIS = 250;

    record Visible(String text, float alpha) {}

    private static SpeechCaption current;

    private final String text;
    private boolean started;
    private long hideAtMillis = Long.MAX_VALUE;

    public SpeechCaption(String text) {
        this.text = text.strip();
    }

    public void started() {
        synchronized (SpeechCaption.class) {
            // The optional audio backend can fail after starting, then the built-in backend takes over.
            if (started) return;
            started = true;
            current = this;
        }
    }

    public void finished() {
        finished(nowMillis());
    }

    void finished(long nowMillis) {
        synchronized (SpeechCaption.class) {
            if (current == this && hideAtMillis == Long.MAX_VALUE) {
                hideAtMillis = nowMillis + LINGER_MILLIS;
            }
        }
    }

    static synchronized Visible visible(boolean enabled, String liveText, float liveAlpha, long nowMillis) {
        if (!enabled) return null;
        if (liveText != null) return new Visible(liveText, liveAlpha);
        if (current == null || current.text.isEmpty()) return null;
        if (nowMillis >= current.hideAtMillis) {
            current = null;
            return null;
        }
        float alpha = current.hideAtMillis == Long.MAX_VALUE
                ? 1f
                : Math.min(1f, (current.hideAtMillis - nowMillis) / (float) FADE_MILLIS);
        return new Visible(current.text, alpha);
    }

    static long nowMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    public static synchronized void clear() {
        current = null;
    }
}
