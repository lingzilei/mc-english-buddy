package dev.friendai.foundation.speech;

import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Unannotated text and the ordered changes in its delivery, measured in UTF-16 offsets. */
public record SpeechUtterance(String text, List<Cue> emotions) {
    public SpeechUtterance {
        emotions = List.copyOf(emotions);
    }

    public static SpeechUtterance plain(String text) {
        return new SpeechUtterance(text, List.of());
    }

    public SpeechEmotion lastEmotion() {
        return emotions.isEmpty() ? null : emotions.getLast().emotion();
    }

    public SpeechUtterance strip() {
        String stripped = text.stripLeading();
        int start = text.length() - stripped.length();
        return slice(start, start + stripped.stripTrailing().length());
    }

    public SpeechUtterance slice(int start, int end) {
        if (start == 0 && end == text.length()) return this;
        String part = text.substring(start, end);
        if (part.isEmpty() || emotions.isEmpty()) return plain(part);
        List<Cue> cues = new ArrayList<>();
        for (Cue cue : emotions) {
            if (cue.offset() >= end) break;
            addCue(cues, Math.max(0, cue.offset() - start), cue.emotion());
        }
        return new SpeechUtterance(part, cues);
    }

    public SpeechUtterance replace(Pattern pattern, String literal) {
        return replace(pattern, literal, 0);
    }

    public SpeechUtterance keepGroup(Pattern pattern, int group) {
        return replace(pattern, "", group);
    }

    /**
     * An edit moves a cue in removed text to the next retained character. If multiple cues land there,
     * the latest one governs that character.
     */
    private SpeechUtterance replace(Pattern pattern, String literal, int group) {
        var matcher = pattern.matcher(text);
        if (!matcher.find()) return this;
        if (emotions.isEmpty())
            return plain(matcher.replaceAll(group == 0 ? Matcher.quoteReplacement(literal) : "$" + group));
        StringBuilder out = new StringBuilder(text.length());
        List<Cue> cues = new ArrayList<>();
        int previousEnd = 0;
        int next = 0;
        do {
            int shift = out.length() - previousEnd;
            out.append(text, previousEnd, matcher.start());
            int replacementStart = out.length();
            if (group == 0) {
                out.append(literal);
            } else {
                out.append(text, matcher.start(group), matcher.end(group));
            }
            while (next < emotions.size() && emotions.get(next).offset() < matcher.end()) {
                Cue cue = emotions.get(next++);
                int offset;
                if (cue.offset() < matcher.start()) {
                    offset = cue.offset() + shift;
                } else if (group == 0) {
                    offset = out.length();
                } else {
                    offset = replacementStart
                            + Math.clamp(cue.offset() - matcher.start(group), 0, out.length() - replacementStart);
                }
                addCue(cues, offset, cue.emotion());
            }
            previousEnd = matcher.end();
        } while (matcher.find());
        int shift = out.length() - previousEnd;
        out.append(text, previousEnd, text.length());
        while (next < emotions.size()) {
            Cue cue = emotions.get(next++);
            addCue(cues, cue.offset() + shift, cue.emotion());
        }
        if (!cues.isEmpty() && cues.getLast().offset() == out.length()) cues.removeLast();
        return new SpeechUtterance(out.toString(), cues);
    }

    private static void addCue(List<Cue> cues, int offset, SpeechEmotion emotion) {
        if (!cues.isEmpty() && cues.getLast().offset() == offset) cues.removeLast();
        if (cues.isEmpty() || cues.getLast().emotion() != emotion) cues.add(new Cue(offset, emotion));
    }
}
