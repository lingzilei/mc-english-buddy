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
    // A model that omits the closer must not hold up an already-complete sentence.
    private static final int MAX_PENDING_TAG_LENGTH = 32;
    private static final int TAG_FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS;
    private static final String OPENERS = "<[＜［【";
    private static final String CLOSERS = ">]＞］】";
    private static final String OPEN = "[" + Pattern.quote(OPENERS) + "]";
    private static final String CLOSE = "[" + Pattern.quote(CLOSERS) + "]";
    // Some models wrap spans as <emotion:x>...</emotion:x>; the closing form ends the span.
    private static final String PREFIX = OPEN + "\\h*+(?:/\\h*+)?emotion\\h*+[:=：＝]";
    private static final String VALUE_CHAR = "[^\\s" + Pattern.quote(OPENERS + CLOSERS + ".!?。！？") + "]";
    private static final String WORD = VALUE_CHAR + "++";
    private static final String CLOSED_VALUE = "\\h*+((?:" + WORD + "(?:\\h++" + WORD + ")*+)?+)\\h*+" + CLOSE;
    private static final Pattern CLOSED_TAG = Pattern.compile(PREFIX + CLOSED_VALUE, TAG_FLAGS);
    // Without a closer, only an immediate value belongs to the tag. The next word may be the reply.
    private static final Pattern TAG =
            Pattern.compile(PREFIX + "(?:" + CLOSED_VALUE + "|(" + VALUE_CHAR + "*+))\\h*+", TAG_FLAGS);
    private static final Pattern BARE_TAG =
            Pattern.compile(OPEN + "\\h*+(?:/\\h*+)?emotion\\h*+(?:" + CLOSE + "|\\z)", TAG_FLAGS);

    static ReplyProsody parse(String raw, SpeechEmotion fallback) {
        var matcher = TAG.matcher(raw);
        StringBuilder plain = new StringBuilder();
        List<Cue> cues = new ArrayList<>();
        SpeechEmotion emotion = fallback;
        int next = 0;
        while (matcher.find()) {
            append(plain, cues, raw.substring(next, matcher.start()), emotion);
            String value = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            emotion = closes(matcher.group()) ? fallback : SpeechEmotion.byTag(value, fallback);
            next = matcher.end();
        }
        int pending = pendingTagStart(raw);
        int end = raw.length();
        if (pending >= next
                && pending < end
                && (raw.charAt(pending) == '<' || !raw.substring(pending + 1).isBlank())) {
            end = pending;
        }
        append(plain, cues, raw.substring(next, end), emotion);
        return new ReplyProsody(new SpeechUtterance(plain.toString(), cues), pending < raw.length());
    }

    static SpeechUtterance stripResidualTags(SpeechUtterance line) {
        return line.replace(TAG, " ").replace(BARE_TAG, " ");
    }

    private static boolean closes(String tag) {
        for (int i = 1; i < tag.length(); i++) {
            char c = tag.charAt(i);
            if (c == '/') return true;
            if (!Character.isWhitespace(c)) return false;
        }
        return false;
    }

    private static int pendingTagStart(String raw) {
        int end = raw.length();
        for (int i = end - 1; i >= 0 && end - i < MAX_PENDING_TAG_LENGTH; i--) {
            if (OPENERS.indexOf(raw.charAt(i)) < 0) continue;
            // A mismatched token cannot become a closed tag in a later delta. A prefix at EOF still can.
            var candidate = CLOSED_TAG.matcher(raw).region(i, end);
            if (!candidate.lookingAt() && candidate.hitEnd()) return i;
            break;
        }
        return end;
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
