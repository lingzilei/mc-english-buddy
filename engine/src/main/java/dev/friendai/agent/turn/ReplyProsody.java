package dev.friendai.agent.turn;

import dev.friendai.execution.TaskDisposition;
import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.foundation.speech.SpeechUtterance;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Separates model prosody from reply text before the normal speech guard sees it. */
record ReplyProsody(SpeechUtterance utterance, boolean awaitingTag) {
    private static final String PREFIX = "<emotion:";
    private static final Pattern TAG =
            Pattern.compile("<emotion:([^<>\\r\\n]*)(?:>[ \t]*|(?=[<\\r\\n]|$))", Pattern.CASE_INSENSITIVE);

    static ReplyProsody parse(String raw, SpeechEmotion fallback) {
        var matcher = TAG.matcher(raw);
        StringBuilder plain = new StringBuilder();
        List<Cue> cues = new ArrayList<>();
        SpeechEmotion emotion = fallback;
        int next = 0;
        boolean unfinishedTag = false;
        while (matcher.find()) {
            append(plain, cues, raw.substring(next, matcher.start()), emotion);
            emotion = SpeechEmotion.byTag(matcher.group(1), fallback);
            next = matcher.end();
            unfinishedTag = next == raw.length() && matcher.group().indexOf('>') < 0;
        }
        String tail = raw.substring(next);
        int partial = partialPrefix(tail);
        append(plain, cues, tail.substring(0, partial), emotion);
        unfinishedTag |= partial < tail.length();
        return new ReplyProsody(new SpeechUtterance(plain.toString(), cues), unfinishedTag);
    }

    private static int partialPrefix(String tail) {
        for (int length = Math.min(PREFIX.length() - 1, tail.length()); length > 0; length--) {
            int offset = tail.length() - length;
            if (tail.regionMatches(true, offset, PREFIX, 0, length)) return offset;
        }
        return tail.length();
    }

    private static void append(StringBuilder plain, List<Cue> cues, String part, SpeechEmotion emotion) {
        if (part.isBlank()) {
            plain.append(part);
            return;
        }
        int start = plain.length();
        if (!cues.isEmpty()
                && !Character.isWhitespace(plain.charAt(start - 1))
                && !Character.isWhitespace(part.charAt(0))) {
            plain.append(' ');
            start++;
        }
        if (cues.isEmpty() || (cues.getLast().emotion() != emotion && cues.size() < SpeechEmotion.MAX_CUES)) {
            cues.add(new Cue(start + part.length() - part.stripLeading().length(), emotion));
        }
        plain.append(part);
    }

    static SpeechEmotion forEvents(SpeechEmotion context, List<? extends BrainEvent> events) {
        if (context == SpeechEmotion.URGENT || context == SpeechEmotion.SAD) return context;
        boolean finished = false;
        for (BrainEvent event : events) {
            TaskDisposition disposition = switch (event) {
                case BrainEvent.TaskFinished task -> task.disposition();
                case BrainEvent.PlanFinished plan -> plan.disposition();
                default -> null;
            };
            if (disposition == null) continue;
            if (disposition.failure()) return SpeechEmotion.FRUSTRATED;
            finished |= disposition == TaskDisposition.SUCCESS;
        }
        return finished ? SpeechEmotion.PROUD : context;
    }
}
