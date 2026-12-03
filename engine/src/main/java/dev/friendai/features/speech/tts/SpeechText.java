package dev.friendai.features.speech.tts;

import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.foundation.speech.SpeechUtterance;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Turns an LLM reply into clean utterances that a speech engine can say. */
public final class SpeechText {
    private static final Pattern FENCED_CODE = Pattern.compile("(?s)```.*?```");
    private static final Pattern LINK = Pattern.compile("\\[([^]]*)]\\([^)]*\\)");
    private static final Pattern CHINESE_HINT = Pattern.compile(
            "\\[[^\\[\\]]*\\p{IsHan}[^\\[\\]]*(?:\\]|$)|（[^（）]*\\p{IsHan}[^（）]*）|【[^【】]*\\p{IsHan}[^【】]*】");
    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?|ftp)://\\S+");
    private static final Pattern HEADING = Pattern.compile("(?m)^[ \\t]{0,3}#{1,6}[ \\t]*");
    private static final Pattern MARKDOWN = Pattern.compile("[*_`~]");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern SENTENCE = Pattern.compile("(?<=[.!?…])\\s+");

    private SpeechText() {}

    /** @return non-blank utterances of at most {@code maxChars} characters, in reading order */
    public static List<String> cleanAndSplit(String text, int maxChars) {
        return cleanAndSplit(text, maxChars, false);
    }

    public static List<String> cleanAndSplit(String text, int maxChars, boolean chineseHints) {
        return cleanAndSplit(SpeechUtterance.plain(text == null ? "" : text), maxChars, chineseHints, false).stream()
                .map(SpeechUtterance::text)
                .toList();
    }

    /** Keep each annotated sentence together and preserve the grouping of the original unannotated path. */
    public static List<SpeechUtterance> cleanAndSplit(
            SpeechUtterance reply, int maxChars, boolean chineseHints, boolean speechEmotions) {
        if (maxChars < 1) {
            throw new IllegalArgumentException("maxChars must be positive");
        }
        SpeechUtterance clean = speechEmotions ? reply : SpeechUtterance.plain(reply.text());
        clean = clean.replace(FENCED_CODE, " ").keepGroup(LINK, 1);
        if (chineseHints) clean = clean.replace(CHINESE_HINT, " ");
        clean = clean.replace(URL, " ")
                .replace(HEADING, "")
                .replace(MARKDOWN, "")
                .replace(WHITESPACE, " ")
                .strip();
        if (clean.text().isEmpty()) return List.of();

        List<SpeechUtterance> parts = new ArrayList<>();
        var boundary = SENTENCE.matcher(clean.text());
        int start = 0;
        while (boundary.find()) {
            splitSentence(parts, clean, start, boundary.start(), maxChars);
            start = boundary.end();
        }
        splitSentence(parts, clean, start, clean.text().length(), maxChars);
        return speechEmotions && !reply.emotions().isEmpty() ? parts : group(parts, maxChars, speechEmotions);
    }

    private static void splitSentence(
            List<SpeechUtterance> parts, SpeechUtterance clean, int start, int end, int maxChars) {
        while (end - start > maxChars) {
            int cut = clean.text().lastIndexOf(' ', start + maxChars);
            if (cut <= start) cut = start + maxChars;
            parts.add(clean.slice(start, cut));
            start = clean.text().charAt(cut) == ' ' ? cut + 1 : cut;
        }
        if (start < end) parts.add(clean.slice(start, end));
    }

    private static List<SpeechUtterance> group(List<SpeechUtterance> parts, int maxChars, boolean speechEmotions) {
        List<Cue> cues = speechEmotions ? List.of(new Cue(0, SpeechEmotion.CALM)) : List.of();
        List<SpeechUtterance> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (SpeechUtterance part : parts) {
            if (!current.isEmpty() && current.length() + 1 + part.text().length() > maxChars) {
                out.add(new SpeechUtterance(current.toString(), cues));
                current.setLength(0);
            }
            if (!current.isEmpty()) current.append(' ');
            current.append(part.text());
        }
        if (!current.isEmpty()) out.add(new SpeechUtterance(current.toString(), cues));
        return out;
    }
}
