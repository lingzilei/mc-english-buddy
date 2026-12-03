package dev.friendai.client.voice;

import com.google.gson.JsonParser;
import dev.friendai.agent.turn.LiveVoiceTurn;
import java.util.ArrayList;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** A granted bridge request and its one lease-scoped result path. */
record LiveSupervisorRequest(String text, LiveVoiceTurn turn, BooleanSupplier leaseIsCurrent) {
    private static final Pattern DELEGATION_ID = Pattern.compile("[A-Za-z0-9_-]{1,256}");
    private static final int MAX_CONTEXT_LINES = 4;
    private static final int MAX_CONTEXT_CODE_POINTS = 300;

    static LiveSupervisorRequest read(
            String json, BooleanSupplier leaseIsCurrent, BiConsumer<String, LiveVoiceTurn.Result> reply) {
        var element = JsonParser.parseString(json).getAsJsonObject().get("request");
        if (element != null && element.isJsonNull()) return null;
        if (element == null || !element.isJsonObject()) throw new IllegalArgumentException("Invalid bridge request");
        var request = element.getAsJsonObject();
        String id = LiveBridgeClient.requiredString(request, "id");
        String text = LiveBridgeClient.requiredString(request, "text");
        var context = request.get("context");
        if (!DELEGATION_ID.matcher(id).matches()
                || context == null
                || !context.isJsonArray()
                || context.getAsJsonArray().size() > MAX_CONTEXT_LINES) {
            throw new IllegalArgumentException("Invalid bridge delegation");
        }
        var lines = new ArrayList<LiveVoiceTurn.Line>();
        for (var excerpt : context.getAsJsonArray()) {
            var line = excerpt.getAsJsonObject();
            String role = LiveBridgeClient.requiredString(line, "role");
            String quote = LiveBridgeClient.requiredString(line, "text");
            if (!(role.equals("user") || role.equals("assistant"))
                    || quote.codePointCount(0, quote.length()) > MAX_CONTEXT_CODE_POINTS) {
                throw new IllegalArgumentException("Invalid bridge context line");
            }
            lines.add(new LiveVoiceTurn.Line(role, quote));
        }
        return new LiveSupervisorRequest(
                text, new LiveVoiceTurn(lines, result -> reply.accept(id, result)), leaseIsCurrent);
    }
}
