package dev.friendai.features.speech.tts;

import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.foundation.speech.SpeechUtterance;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Turns an LLM reply into clean utterances that a speech engine can say. */
public final class SpeechText {
    private static final Pattern FENCED_CODE = Pattern.compile("(?s)```.*?```");
    private static final Pattern LINK = Pattern.compile("\\[([^]]*)]\\([^)]*\\)");
    private static final Pattern CHINESE_HINT = Pattern.compile("\\[[^\\[\\]]*\\p{IsHan}[^\\[\\]]*(?:\\]|$)"
            + "|（[^（）]*\\p{IsHan}[^（）]*(?:）|$)"
            + "|【[^【】]*\\p{IsHan}[^【】]*(?:】|$)");
    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?|ftp)://\\S+");
    private static final Pattern HEADING = Pattern.compile("(?m)^[ \\t]{0,3}#{1,6}[ \\t]*");
    private static final Pattern MARKDOWN = Pattern.compile("[*_`~]");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern SENTENCE = Pattern.compile("(?<=[.!?…])\\s+");
    // A one-word clip often sounds like a separate exclamation when it is synthesized on its own.
    private static final int MIN_SEGMENT_WORDS = 2;
    // The JDK groups adjacent Han characters into one token, even when they form a phrase.
    private static final int MIN_HAN_PHRASE_LENGTH = 4;

    /** The text and optional delivery style of one independently synthesized clip. */
    public record Segment(String text, SpeechEmotion emotion) {}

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

    /** Applies the retained cues to a cleaned, length-bounded utterance in reading order. */
    public static List<Segment> splitByEmotion(SpeechUtterance utterance) {
        String text = utterance.text();
        List<Cue> cues = utterance.emotions();
        if (cues.size() < 2) {
            return List.of(
                    new Segment(text, cues.isEmpty() ? null : cues.getFirst().emotion()));
        }

        var words = BreakIterator.getWordInstance(Locale.ROOT);
        List<Cue> starts = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < cues.size(); i++) {
            Cue cue = cues.get(i);
            boolean last = i == cues.size() - 1;
            int end = last ? text.length() : cues.get(i + 1).offset();
            if (isShortSegment(text.substring(cue.offset(), end), words)) {
                if (!last) continue;
                if (!starts.isEmpty()) start = starts.removeLast().offset();
            }
            starts.add(new Cue(start, cue.emotion()));
            start = end;
        }

        List<Segment> segments = new ArrayList<>(starts.size());
        for (int i = 0; i < starts.size(); ) {
            Cue cue = starts.get(i++);
            // A short final fragment must take only its nearest neighbor before equal styles are joined.
            while (i < starts.size() && starts.get(i).emotion() == cue.emotion()) i++;
            int end = i < starts.size() ? starts.get(i).offset() : text.length();
            segments.add(new Segment(text.substring(cue.offset(), end).strip(), cue.emotion()));
        }
        return segments;
    }

    private static boolean isShortSegment(String text, BreakIterator words) {
        words.setText(text);
        int count = 0;
        for (int start = words.first(), end = words.next();
                end != BreakIterator.DONE;
                start = end, end = words.next()) {
            int first = text.codePointAt(start);
            if (Character.UnicodeScript.of(first) == Character.UnicodeScript.HAN
                    && text.codePointCount(start, end) >= MIN_HAN_PHRASE_LENGTH) return false;
            if (Character.isLetterOrDigit(first) && ++count == MIN_SEGMENT_WORDS) return false;
        }
        return true;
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
