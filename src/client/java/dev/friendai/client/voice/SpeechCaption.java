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

    public record LiveChild(String text, long hideAtMillis) {}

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
        return new Visible(current.text, fadeAlpha(current.hideAtMillis, nowMillis));
    }

    static LiveChild updateLiveChild(LiveChild previous, String text, long nowMillis) {
        if (!text.isBlank()) {
            if (previous != null
                    && previous.hideAtMillis() == Long.MAX_VALUE
                    && previous.text().equals(text)) {
                return previous;
            }
            return new LiveChild(text, Long.MAX_VALUE);
        }
        if (previous == null || nowMillis >= previous.hideAtMillis()) return null;
        if (previous.hideAtMillis() != Long.MAX_VALUE) return previous;
        return new LiveChild(previous.text(), nowMillis + FADE_MILLIS);
    }

    static Visible visibleLiveChild(boolean enabled, LiveChild child, float liveAlpha, long nowMillis) {
        if (!enabled || child == null || nowMillis >= child.hideAtMillis()) return null;
        return new Visible(child.text(), liveAlpha * fadeAlpha(child.hideAtMillis(), nowMillis));
    }

    private static float fadeAlpha(long hideAtMillis, long nowMillis) {
        return hideAtMillis == Long.MAX_VALUE ? 1f : Math.min(1f, (hideAtMillis - nowMillis) / (float) FADE_MILLIS);
    }

    static long nowMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    public static synchronized void clear() {
        current = null;
    }
}
