package dev.friendai.client.voice;

/**
 * The companion line being read aloud, kept as a subtitle for push-to-talk answers and lines the companion starts
 * itself. Family build, owner 12-03: the chat column scrolls away too fast. Shown from the start of the audio until
 * {@link #LINGER_MILLIS} after it ends; a newer line replaces an older one at once. Drawn by {@link SpeechCaptionHud}.
 */
public final class SpeechCaption {
    /** Reference value: a short pause so the last words stay readable after the voice stops. */
    static final long LINGER_MILLIS = 1_500;
    static final long FADE_MILLIS = 250;

    record Line(String text, long token, long shownAtMillis, long hideAtMillis) {}

    record Visible(String text, float alpha) {}

    private static Line current;
    private static long tokens;

    private SpeechCaption() {}

    /** Shows {@code text} as the line now being spoken and returns the token {@link #finish} takes back. */
    public static synchronized long show(String text, long nowMillis) {
        current = new Line(text == null ? "" : text.strip(), ++tokens, nowMillis, Long.MAX_VALUE);
        return current.token();
    }

    /** Starts the linger of the line {@code token} showed; a newer line is left alone. */
    public static synchronized void finish(long token, long nowMillis) {
        if (current != null && current.token() == token && current.hideAtMillis() == Long.MAX_VALUE) {
            current = new Line(current.text(), token, current.shownAtMillis(), nowMillis + LINGER_MILLIS);
        }
    }

    /** The line to draw at {@code nowMillis} with its opacity, or {@code null} when nothing is shown. */
    static synchronized Visible visible(long nowMillis) {
        if (current == null || current.text().isEmpty()) return null;
        if (nowMillis >= current.hideAtMillis()) {
            current = null;
            return null;
        }
        float in = Math.min(1f, Math.max(0f, (nowMillis - current.shownAtMillis()) / (float) FADE_MILLIS));
        float out = current.hideAtMillis() == Long.MAX_VALUE
                ? 1f
                : Math.min(1f, (current.hideAtMillis() - nowMillis) / (float) FADE_MILLIS);
        return new Visible(current.text(), Math.min(in, out));
    }

    static synchronized void clear() {
        current = null;
    }
}
