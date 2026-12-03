package dev.friendai.client.voice;

import java.util.concurrent.TimeUnit;

/**
 * One playback clip's subtitle. The playback worker publishes it when the audio backend starts. The HUD reads it
 * from then until the end of the linger, unless another clip starts or playback is stopped.
 */
public final class SpeechCaption {
    record Visible(String text, float alpha) {}

    public record LiveChild(String text, long hideAtMillis, int fadeMillis) {}

    private static SpeechCaption current;

    private final String text;
    private final int lingerMillis;
    private final int fadeMillis;
    private boolean started;
    private long hideAtMillis = Long.MAX_VALUE;

    public SpeechCaption(String text, int lingerMillis, int fadeMillis) {
        this.text = text.strip();
        this.lingerMillis = lingerMillis;
        this.fadeMillis = Math.min(lingerMillis, fadeMillis);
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
                hideAtMillis = nowMillis + lingerMillis;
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
        return new Visible(current.text, fadeAlpha(current.hideAtMillis, nowMillis, current.fadeMillis));
    }

    static LiveChild updateLiveChild(LiveChild previous, String text, long nowMillis, int fadeMillis) {
        if (!text.isBlank()) {
            if (previous != null
                    && previous.hideAtMillis() == Long.MAX_VALUE
                    && previous.text().equals(text)) {
                return previous;
            }
            return new LiveChild(text, Long.MAX_VALUE, 0);
        }
        if (previous == null || nowMillis >= previous.hideAtMillis()) return null;
        if (previous.hideAtMillis() != Long.MAX_VALUE) return previous;
        return fadeMillis == 0 ? null : new LiveChild(previous.text(), nowMillis + fadeMillis, fadeMillis);
    }

    static Visible visibleLiveChild(boolean enabled, LiveChild child, float liveAlpha, long nowMillis) {
        if (!enabled || child == null || nowMillis >= child.hideAtMillis()) return null;
        return new Visible(child.text(), liveAlpha * fadeAlpha(child.hideAtMillis(), nowMillis, child.fadeMillis()));
    }

    private static float fadeAlpha(long hideAtMillis, long nowMillis, int fadeMillis) {
        return fadeMillis == 0 ? 1f : Math.min(1f, (hideAtMillis - nowMillis) / (float) fadeMillis);
    }

    static long nowMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    public static synchronized void clear() {
        current = null;
    }
}
