package dev.friendai.agent.chat;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.foundation.movement.PaceMode;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A deliberately small grammar for the orders that must work without a model. An exact phrase becomes the same tool
 * call the model would make; everything else returns empty and still goes to the brain.
 */
public final class LocalOrders {
    private static final Set<String> FOLLOW = Set.of(
            "follow me",
            "follow",
            "follow us",
            "come along",
            "come with me",
            "иди за мной",
            "следуй за мной",
            "пойдем",
            "пойдём",
            "пошли",
            "иди со мной",
            "跟着我",
            "跟我",
            "跟上我",
            "跟随我",
            "跟我来",
            "跟我走");
    private static final Set<String> STAY = Set.of(
            "stay",
            "stay here",
            "wait here",
            "оставайся",
            "оставайся здесь",
            "стой",
            "жди здесь",
            "подожди здесь",
            "在这里等",
            "原地等");
    private static final Set<String> CONVERSATIONAL_WAIT =
            Set.of("wait", "wait a moment", "wait a second", "wait a bit", "жди", "подожди", "等一下", "等我一下", "等一等");
    private static final Set<String> COME = Set.of(
            "come",
            "come here",
            "come to me",
            "подойди",
            "подойди ко мне",
            "иди сюда",
            "ко мне",
            "过来",
            "到我这里来",
            "到我这儿来");
    private static final Set<String> STOP = Set.of(
            "stop",
            "stop it",
            "stop now",
            "stop it now",
            "halt",
            "стоп",
            "остановись",
            "хватит",
            "перестань",
            "прекрати",
            "停下",
            "停下来",
            "停止",
            "别动");
    private static final Set<String> RUN =
            Set.of("hurry", "hurry up", "faster", "go faster", "speed up", "快点", "快一点", "走快点", "加快速度");
    private static final Set<String> WALK = Set.of("slow down", "slower", "go slower", "慢点", "慢一点", "走慢点", "放慢速度");
    private static final Set<String> STATUS = Set.of("status", "статус");
    private static final Set<String> INVENTORY = Set.of("inventory", "show inventory", "инвентарь", "покажи инвентарь");

    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern TERMINAL_PUNCTUATION = Pattern.compile("[.!?,;:。！？、，；：]+$");
    private static final Pattern POLITE_PREFIX = Pattern.compile(
            "^(?:(?:please|can you|could you|would you|will you|пожалуйста|можешь|ты можешь|не мог бы ты)(?: ?[,，] ?| )|请 ?[,，]? ?)+");
    private static final Pattern POLITE_SUFFIX = Pattern.compile("(?: ?[,，] ?| )(?:please|пожалуйста)$");

    private static final Set<String> QUESTION_WORDS = Set.of(
            "why", "how", "what", "when", "where", "who", "which", "did", "do ", "does ", "почему", "как", "что",
            "когда", "где", "кто");

    private LocalOrders() {}

    /** These waits can be conversational, so the caller checks for active work before running them locally. */
    public static boolean isConversationalWait(String text) {
        return CONVERSATIONAL_WAIT.contains(normalize(text));
    }

    public static Optional<ToolCall> parse(String text) {
        String normalized = normalize(text);
        if (normalized.isEmpty() || QUESTION_WORDS.stream().anyMatch(normalized::startsWith)) {
            return Optional.empty();
        }
        if (FOLLOW.contains(normalized)) {
            return Optional.of(call("follow_player", new JsonObject()));
        }
        if (STAY.contains(normalized) || CONVERSATIONAL_WAIT.contains(normalized)) {
            return Optional.of(call("stay", new JsonObject()));
        }
        if (COME.contains(normalized)) {
            JsonObject args = new JsonObject();
            args.addProperty("target", "owner");
            return Optional.of(call("go_to", args));
        }
        if (STOP.contains(normalized)) {
            return Optional.of(call("stop", new JsonObject()));
        }
        if (RUN.contains(normalized)) {
            return Optional.of(pace(PaceMode.RUN));
        }
        if (WALK.contains(normalized)) {
            return Optional.of(pace(PaceMode.WALK));
        }
        if (STATUS.contains(normalized)) {
            return Optional.of(call("queue_show", new JsonObject()));
        }
        if (INVENTORY.contains(normalized)) {
            return Optional.of(call("get_inventory", new JsonObject()));
        }
        return Optional.empty();
    }

    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String value = WHITESPACE
                .matcher(text.toLowerCase(Locale.ROOT))
                .replaceAll(" ")
                .strip();
        value = TERMINAL_PUNCTUATION.matcher(value).replaceFirst("").stripTrailing();
        value = POLITE_PREFIX.matcher(value).replaceFirst("");
        // Keep punctuation within the order, where it may separate clauses.
        return POLITE_SUFFIX.matcher(value).replaceFirst("");
    }

    private static ToolCall pace(PaceMode mode) {
        JsonObject args = new JsonObject();
        args.addProperty("mode", mode.label());
        return call("set_pace", args);
    }

    private static ToolCall call(String name, JsonObject args) {
        return new ToolCall("local-" + name, name, args, args.toString(), null);
    }
}
