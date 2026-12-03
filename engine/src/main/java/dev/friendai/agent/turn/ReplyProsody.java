package dev.friendai.agent.turn;

import dev.friendai.execution.TaskDisposition;
import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Separates model prosody from reply text before the normal speech guard sees it. */
record ReplyProsody(String text, List<Cue> cues, boolean awaitingTag) {
    private static final String PREFIX = "<emotion:";
    private static final Pattern TAG =
            Pattern.compile("<emotion:([^<>\\r\\n]*)(?:>[ \t]*|(?=[<\\r\\n]|$))", Pattern.CASE_INSENSITIVE);
    private static final Pattern SENTENCE_END = Pattern.compile("(?:[.!?…](?=\\s|$)|[。！？])(?!\\s*[\\[（【])");
    private static final Pattern SPACE = Pattern.compile("\\s+");

    static ReplyProsody parse(String raw, SpeechEmotion fallback) {
        var matcher = TAG.matcher(raw);
        StringBuilder plain = new StringBuilder();
        List<Cue> cues = new ArrayList<>();
        SpeechEmotion emotion = fallback;
        int next = 0;
        boolean unfinishedTag = false;
        while (matcher.find()) {
            append(plain, cues, raw.substring(next, matcher.start()), emotion, fallback);
            emotion = SpeechEmotion.byTag(matcher.group(1), fallback);
            next = matcher.end();
            unfinishedTag = next == raw.length() && matcher.group().indexOf('>') < 0;
        }
        String tail = raw.substring(next);
        int partial = partialPrefix(tail);
        append(plain, cues, tail.substring(0, partial), emotion, fallback);
        unfinishedTag |= partial < tail.length();
        return new ReplyProsody(plain.toString(), List.copyOf(cues), unfinishedTag);
    }

    private static int partialPrefix(String tail) {
        for (int length = Math.min(PREFIX.length() - 1, tail.length()); length > 0; length--) {
            int offset = tail.length() - length;
            if (tail.regionMatches(true, offset, PREFIX, 0, length)) return offset;
        }
        return tail.length();
    }

    private static void append(
            StringBuilder plain, List<Cue> cues, String part, SpeechEmotion emotion, SpeechEmotion fallback) {
        var boundary = SENTENCE_END.matcher(part);
        if (emotion == fallback || !boundary.find()) {
            append(plain, cues, part, emotion, true);
            return;
        }
        append(plain, cues, part.substring(0, boundary.end()), emotion, true);
        append(plain, cues, part.substring(boundary.end()), fallback, false);
    }

    private static void append(
            StringBuilder plain, List<Cue> cues, String part, SpeechEmotion emotion, boolean separate) {
        if (part.isBlank()) {
            plain.append(part);
            return;
        }
        int start = plain.length();
        if (separate
                && !cues.isEmpty()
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

    /** Project normalized stream text back onto its accumulated input, keeping cues with their own words. */
    List<Cue> forDelivery(String delivered, int from, SpeechEmotion fallback) {
        if (delivered.isBlank()) return List.of();
        if (cues.size() == 1) return List.of(new Cue(0, cues.getFirst().emotion()));
        String normalized = SPACE.matcher(text.strip()).replaceAll(" ");
        String spoken = SPACE.matcher(delivered.strip()).replaceAll(" ");
        int start = from == 0 && normalized.equals(spoken) ? 0 : normalized.indexOf(spoken, from);
        if (start < 0) return List.of(new Cue(0, fallback));
        int end = start + spoken.length();
        List<Cue> result = new ArrayList<>();
        SpeechEmotion initial = fallback;
        for (Cue cue : cues) {
            int index = SPACE.matcher(text.stripLeading().substring(0, cue.offset() - leadingSpace(text)))
                    .replaceAll(" ")
                    .length();
            if (index <= start) {
                initial = cue.emotion();
            } else if (index < end) {
                int local = offsetIn(delivered, index - start);
                result.add(new Cue(local, cue.emotion()));
            }
        }
        result.addFirst(new Cue(0, initial));
        return result;
    }

    private static int leadingSpace(String text) {
        return text.length() - text.stripLeading().length();
    }

    private static int offsetIn(String text, int normalizedOffset) {
        int leading = leadingSpace(text);
        for (int index = leading; index < text.length(); index++) {
            char current = text.charAt(index);
            if (Character.isWhitespace(current) && (index == leading || Character.isWhitespace(text.charAt(index - 1))))
                continue;
            if (normalizedOffset-- == 0) return index;
        }
        return text.length();
    }

    int after(String delivered, int from) {
        String normalized = SPACE.matcher(text.strip()).replaceAll(" ");
        String spoken = SPACE.matcher(delivered.strip()).replaceAll(" ");
        int start = normalized.indexOf(spoken, from);
        return start < 0 ? from : start + spoken.length();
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
