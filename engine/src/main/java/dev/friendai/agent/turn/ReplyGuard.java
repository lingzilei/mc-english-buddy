package dev.friendai.agent.turn;

import dev.friendai.foundation.speech.SpeechUtterance;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns the model's assistant text into the text the player should see. Pure Java: no Minecraft
 * types, and it never throws.
 */
public final class ReplyGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/brain");

    /** The model's control token for "say nothing this turn". */
    public static final String SILENT = "[silent]";

    private static final Pattern SENTINEL = Pattern.compile("(?i)[`*]*\\[\\s*silent\\s*\\][`*]*");
    private static final Pattern TASK_ID = Pattern.compile("(?i)\\btask\\s*#?\\s*\\d+\\b");
    private static final Pattern NAMESPACE = Pattern.compile("\\bminecraft:");
    private static final Pattern PAREN_TRIPLE = Pattern.compile("\\(\\s*-?\\d+(?:[ ,]+-?\\d+){2}\\s*\\)");
    private static final Pattern CONTEXT_TRIPLE =
            Pattern.compile("(?iu)(?<![\\p{L}\\d])(?:at|near|around|в|на|около)\\s+-?\\d+(?:[ ,]+-?\\d+){2}(?![\\d])");
    private static final Pattern XYZ_TRIPLE =
            Pattern.compile("(?iu)\\bx\\s*=\\s*-?\\d+\\s*[,;]?\\s*y\\s*=\\s*-?\\d+\\s*[,;]?\\s*z\\s*=\\s*-?\\d+");
    private static final Pattern LABEL_TRIPLE = Pattern.compile("(?iu)(?<![\\p{L}])"
            + "(?:(?:your|my|тво\\p{L}*|мо\\p{L}*)\\s+)?"
            + "(?:coordinates?|coords?|position|location|координат\\p{L}*|позици\\p{L}*)"
            + "(?:\\s+\\p{L}{1,12}){0,3}\\s*:?\\s*"
            + "-?\\d+(?:[ ,]+-?\\d+){2}[.!?]?(?![\\d])");
    private static final Pattern EMPTY_BRACKETS = Pattern.compile("\\(\\s*\\)");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s{2,}");
    private static final Pattern SPACE_BEFORE_PUNCT = Pattern.compile("\\s+([,.!?;:])");
    private static final Pattern LEADING_PUNCT = Pattern.compile("^[\\s,;:.!?]+");
    private static final Pattern PUNCT_ONLY = Pattern.compile("[\\s\\p{Punct}]*");
    private static final Pattern COORDINATE_CUES =
            Pattern.compile("(?iu)(?<![\\p{L}])(?:where|coords|coordinates|location|locate|position)(?![\\p{L}])"
                    + "|(?<![\\p{L}])где(?![\\p{L}])|координат|местоположен");
    /**
     * The tag names of the function-call dialects some models write into the message body instead of the call
     * channel: {@code <tool_calls><invoke name=..><parameter name=..>}, its {@code antml:} spelling and the
     * {@code <function=name>} form. A dialect nobody wrote is simply never matched.
     */
    private static final String TOOL_TAG =
            "(?:tool_calls?|function_calls?|function|tool_use|tool_result|invoke|parameter|antml:invoke|antml:parameter)";
    /** A complete leaked call: the outer element and everything it wraps. */
    private static final Pattern TOOL_MARKUP_BLOCK = Pattern.compile("(?is)<(" + TOOL_TAG + ")\\b[^>]*>.*?</\\1\\s*>");
    /**
     * A leaked opening tag with no close: the model kept writing markup to the end of its message, so the rest is
     * markup too and cannot be salvaged as a sentence.
     */
    private static final Pattern TOOL_MARKUP_OPEN_TO_END = Pattern.compile("(?is)<" + TOOL_TAG + "\\b[^>]*>.*\\z");
    /** A bare opening or closing tag left over from a partly stripped call. */
    private static final Pattern TOOL_MARKUP_TAG = Pattern.compile("(?is)</?" + TOOL_TAG + "\\b[^>]*>");
    /** Chat-template control tokens such as {@code <|im_end|>} that leak in the same way. */
    private static final Pattern CONTROL_TOKEN = Pattern.compile("<\\|[^|<>]{1,40}\\|>");

    private ReplyGuard() {}

    /**
     * @param reply              the model's assistant text
     * @param coordinatesAllowed whether this turn may mention coordinates
     * @param lastSpoken         the last text spoken in this conversation, or null
     * @param internalNames      tool names available in this turn; only underscored ones are removed
     * @return the text to speak, or empty for silence
     */
    public static Optional<String> filter(
            String reply, boolean coordinatesAllowed, String lastSpoken, Set<String> internalNames) {
        return filter(reply, coordinatesAllowed, lastSpoken == null ? List.of() : List.of(lastSpoken), internalNames);
    }

    /**
     * @param recentSpoken the lines the player just heard, newest first; a reply that only restates one of
     *                     them is dropped
     */
    public static Optional<String> filter(
            String reply, boolean coordinatesAllowed, List<String> recentSpoken, Set<String> internalNames) {
        return filterDetailed(reply, coordinatesAllowed, recentSpoken, internalNames)
                .text();
    }

    /** Why a reply produced no line for the player. */
    public enum Silence {
        SENTINEL,
        TOOL_MARKUP,
        EMPTY,
        REPEAT;

        /** The short English token the diagnostics log records. */
        public String token() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** The line to speak, or the reason there is none. */
    public record Filtered(SpeechUtterance utterance, Silence silence) {
        public Optional<String> text() {
            return Optional.ofNullable(utterance).map(SpeechUtterance::text);
        }

        static Filtered silent(Silence reason) {
            return new Filtered(null, reason);
        }
    }

    /**
     * The same guard as {@link #filter}, with the reason a reply was dropped so the log can say why the owner heard
     * nothing.
     */
    public static Filtered filterDetailed(
            String reply, boolean coordinatesAllowed, List<String> recentSpoken, Set<String> internalNames) {
        return filterDetailed(
                SpeechUtterance.plain(reply == null ? "" : reply),
                coordinatesAllowed,
                recentSpoken,
                internalNames,
                false);
    }

    static Filtered filterDetailed(
            SpeechUtterance reply, boolean coordinatesAllowed, List<String> recentSpoken, Set<String> internalNames) {
        return filterDetailed(reply, coordinatesAllowed, recentSpoken, internalNames, true);
    }

    private static Filtered filterDetailed(
            SpeechUtterance reply,
            boolean coordinatesAllowed,
            List<String> recentSpoken,
            Set<String> internalNames,
            boolean logResidualTagRemoval) {
        try {
            SpeechUtterance line = reply.strip();
            if (line.text().isEmpty()) {
                return Filtered.silent(Silence.EMPTY);
            }
            line = line.replace(SENTINEL, " ").strip();
            if (line.text().isEmpty()) {
                return Filtered.silent(Silence.SENTINEL);
            }
            line = stripToolMarkup(line).strip();
            if (line.text().isEmpty()) {
                return Filtered.silent(Silence.TOOL_MARKUP);
            }

            line = line.replace(TASK_ID, " ").replace(NAMESPACE, "");
            if (internalNames != null) {
                for (String name : internalNames) {
                    if (name == null || !name.contains("_")) {
                        continue;
                    }
                    Pattern namePattern = Pattern.compile("(?<![\\w:])" + Pattern.quote(name) + "(?![\\w:])");
                    line = line.replace(namePattern, " ");
                }
            }

            if (!coordinatesAllowed) {
                line = line.replace(PAREN_TRIPLE, " ")
                        .replace(CONTEXT_TRIPLE, " ")
                        .replace(LABEL_TRIPLE, " ")
                        .replace(XYZ_TRIPLE, " ");
            }

            // An earlier edit (such as removing a namespace) can expose markup the prosody parser never saw.
            SpeechUtterance withoutTags = ReplyProsody.stripResidualTags(line);
            if (logResidualTagRemoval && withoutTags != line) {
                LOGGER.warn("Removed residual emotion markup from a model reply");
            }
            line = withoutTags
                    .replace(EMPTY_BRACKETS, " ")
                    .replace(MULTI_SPACE, " ")
                    .keepGroup(SPACE_BEFORE_PUNCT, 1)
                    .replace(LEADING_PUNCT, "")
                    .strip();
            String text = line.text();
            if (text.isEmpty() || PUNCT_ONLY.matcher(text).matches()) {
                return Filtered.silent(Silence.EMPTY);
            }
            if (recentSpoken != null && SpeechRepeat.repeatsAny(text, recentSpoken)) {
                return Filtered.silent(Silence.REPEAT);
            }
            return new Filtered(line, null);
        } catch (RuntimeException e) {
            return Filtered.silent(Silence.EMPTY);
        }
    }

    /**
     * Removes a tool call the model typed into its message instead of returning it as a call. Nothing here executes:
     * the markup is dropped so the player never reads it, and a reply that was only markup becomes silence.
     */
    private static SpeechUtterance stripToolMarkup(SpeechUtterance line) {
        return line.replace(TOOL_MARKUP_BLOCK, " ")
                .replace(TOOL_MARKUP_OPEN_TO_END, " ")
                .replace(TOOL_MARKUP_TAG, " ")
                .replace(CONTROL_TOKEN, " ");
    }

    /** True when the player's message asks where something is. */
    public static boolean playerAskedForCoordinates(String message) {
        return message != null
                && !message.isBlank()
                && COORDINATE_CUES.matcher(message).find();
    }
}
