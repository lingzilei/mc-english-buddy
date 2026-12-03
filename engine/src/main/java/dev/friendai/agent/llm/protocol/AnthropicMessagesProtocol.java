package dev.friendai.agent.llm.protocol;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.JsonHttpTransport;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmRequest;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ThinkingBlock;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.llm.provider.Endpoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/** Anthropic Messages API wire format. */
public final class AnthropicMessagesProtocol implements LlmProtocol {
    // Adaptive thinking shares max_tokens with visible text. Room for reasoning keeps small reply caps usable.
    public static final int MIN_ADAPTIVE_MAX_TOKENS = 8192;
    // These families default to thinking and reject custom sampling parameters even when thinking is off.
    private static final Pattern DEFAULT_THINKING =
            Pattern.compile("^claude-(?:(?:opus|sonnet|haiku)-5|opus-4-[78]|fable-|mythos)");

    public static boolean usesThinking(String model, String effort) {
        return effort != null || DEFAULT_THINKING.matcher(model).find();
    }

    private final JsonHttpTransport transport;

    public AnthropicMessagesProtocol(JsonHttpTransport transport) {
        this.transport = transport;
    }

    @Override
    public String id() {
        return "anthropic_messages";
    }

    private static Map<String, String> headers(Endpoint endpoint) {
        Map<String, String> h = ProtocolSupport.headers(endpoint);
        h.put("anthropic-version", "2023-06-01");
        // Lets a request set thinking.block_binding (below); without it a mismatched block is a hard 400.
        h.put("anthropic-beta", "thinking-binding-controls-2026-08-01");
        return h;
    }

    @Override
    public CompletableFuture<LlmResponse> complete(Endpoint endpoint, LlmRequest request) {
        return ProtocolSupport.decode(
                transport.postJson(
                        ProtocolSupport.uri(endpoint, "/messages"),
                        headers(endpoint),
                        toWire(request),
                        request.telemetry()),
                this::fromWire);
    }

    @Override
    public CompletableFuture<List<String>> listModels(Endpoint endpoint) {
        return ProtocolSupport.decode(
                transport.getJson(ProtocolSupport.uri(endpoint, "/models"), headers(endpoint)),
                o -> ProtocolSupport.idsOf(ProtocolSupport.arr(o, "data"), "id"));
    }

    public JsonObject toWire(LlmRequest r) {
        JsonObject body = new JsonObject();
        body.addProperty("model", r.model());
        // A prompt with no declared stable prefix keeps the plain string form: block form exists only to carry the
        // cache breakpoint.
        if (r.system().hasStablePart()) {
            body.add("system", systemBlocks(r.system()));
        } else {
            body.addProperty("system", r.system().text());
        }
        boolean thinking = usesThinking(r.model(), r.reasoningEffort());
        body.addProperty("max_tokens", r.maxTokens());
        if (r.reasoningEffort() != null) {
            JsonObject outputConfig = new JsonObject();
            outputConfig.addProperty("effort", r.reasoningEffort());
            body.add("output_config", outputConfig);
            JsonObject adaptive = new JsonObject();
            adaptive.addProperty("type", "adaptive");
            // The system prompt carries live game state, and one conversation can switch between models (dialogue,
            // events, actions), so a replayed signed block may no longer match its prefix or model. Drop such a
            // block for this request instead of failing the turn (official preserved-thinking control).
            JsonObject binding = new JsonObject();
            binding.addProperty("prefix_mismatch_behavior", "drop_block");
            adaptive.add("block_binding", binding);
            body.add("thinking", adaptive);
        }
        if (!thinking && r.temperature() != null) {
            body.addProperty("temperature", r.temperature());
        }
        if (r.tools() != null && !r.tools().isEmpty()) {
            JsonArray tools = new JsonArray();
            for (ToolSpec t : r.tools()) {
                JsonObject tool = new JsonObject();
                tool.addProperty("name", t.name());
                tool.addProperty("description", t.description());
                tool.add("input_schema", t.parametersSchema());
                tools.add(tool);
            }
            body.add("tools", tools);
        }
        JsonArray messages = new JsonArray();
        JsonObject pendingUser = null;
        // Only the current tool-use turn requires its signed reasoning. A fresh user turn may omit prior blocks.
        int activeTurnStart = 0;
        for (int i = 0; i < r.messages().size(); i++) {
            if (r.messages().get(i).role() == Role.USER) activeTurnStart = i;
        }
        for (int index = 0; index < r.messages().size(); index++) {
            Message m = r.messages().get(index);
            switch (m.role()) {
                case USER, TOOL -> {
                    if (pendingUser == null) {
                        pendingUser = new JsonObject();
                        pendingUser.addProperty("role", "user");
                        pendingUser.add("content", new JsonArray());
                    }
                    JsonObject block = new JsonObject();
                    if (m.role() == Role.TOOL) {
                        block.addProperty("type", "tool_result");
                        block.addProperty("tool_use_id", m.toolCallId());
                        block.addProperty("content", m.text());
                    } else {
                        block.addProperty("type", "text");
                        block.addProperty("text", m.text());
                    }
                    pendingUser.getAsJsonArray("content").add(block);
                }
                case ASSISTANT -> {
                    if (pendingUser != null) {
                        messages.add(pendingUser);
                        pendingUser = null;
                    }
                    JsonObject a = new JsonObject();
                    a.addProperty("role", "assistant");
                    JsonArray content = new JsonArray();
                    var thinkingBlocks = index >= activeTurnStart ? m.thinking() : List.<ThinkingBlock>of();
                    var blocks = thinkingBlocks.iterator();
                    ThinkingBlock next = blocks.hasNext() ? blocks.next() : null;
                    while (next != null && next.beforeToolCall() == 0 && next.beforeText()) {
                        content.add(JsonParser.parseString(next.json()));
                        next = blocks.hasNext() ? blocks.next() : null;
                    }
                    if (!m.text().isEmpty()) {
                        JsonObject text = new JsonObject();
                        text.addProperty("type", "text");
                        text.addProperty("text", m.text());
                        content.add(text);
                    }
                    for (int i = 0; i <= m.toolCalls().size(); i++) {
                        while (next != null && next.beforeToolCall() == i) {
                            content.add(JsonParser.parseString(next.json()));
                            next = blocks.hasNext() ? blocks.next() : null;
                        }
                        if (i == m.toolCalls().size()) break;
                        ToolCall c = m.toolCalls().get(i);
                        JsonObject use = new JsonObject();
                        use.addProperty("type", "tool_use");
                        use.addProperty("id", c.id());
                        use.addProperty("name", c.name());
                        use.add("input", c.arguments() == null ? new JsonObject() : c.arguments());
                        content.add(use);
                    }
                    a.add("content", content);
                    messages.add(a);
                }
            }
        }
        if (pendingUser != null) {
            messages.add(pendingUser);
        }
        body.add("messages", messages);
        return body;
    }

    /**
     * The system prompt as content blocks. The tool schemas and the stable text are the part of a request that repeats
     * unchanged, so the breakpoint goes at the end of the stable block: everything before it, tools included, is billed
     * at the cache-read price while it stays identical. The volatile remainder follows the breakpoint, uncached.
     */
    private static JsonArray systemBlocks(dev.friendai.agent.llm.model.SystemPrompt system) {
        JsonArray blocks = new JsonArray();
        blocks.add(textBlock(system.stable(), true));
        if (!system.volatileText().isEmpty()) {
            blocks.add(textBlock(system.volatileText(), false));
        }
        return blocks;
    }

    private static JsonObject textBlock(String text, boolean cache) {
        JsonObject block = new JsonObject();
        block.addProperty("type", "text");
        block.addProperty("text", text);
        if (cache) {
            JsonObject control = new JsonObject();
            control.addProperty("type", "ephemeral");
            block.add("cache_control", control);
        }
        return block;
    }

    public LlmResponse fromWire(JsonObject o) {
        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        List<ThinkingBlock> thinking = new ArrayList<>();
        for (JsonElement e : ProtocolSupport.arr(o, "content")) {
            JsonObject block = e.getAsJsonObject();
            String type = ProtocolSupport.str(block, "type");
            if ("text".equals(type)) {
                text.append(ProtocolSupport.str(block, "text"));
            } else if ("thinking".equals(type) || "redacted_thinking".equals(type)) {
                thinking.add(new ThinkingBlock(calls.size(), text.isEmpty(), block.toString()));
            } else if ("tool_use".equals(type)) {
                ProtocolSupport.ToolArguments input = ProtocolSupport.toolArguments(block, "input");
                calls.add(new ToolCall(
                        ProtocolSupport.str(block, "id"),
                        ProtocolSupport.toolName(block, "name"),
                        input.arguments(),
                        input.raw(),
                        null));
            }
        }
        String stopReason = ProtocolSupport.str(o, "stop_reason");
        StopReason stop = switch (stopReason == null ? "" : stopReason) {
            case "tool_use" -> StopReason.TOOL_USE;
            case "end_turn", "stop_sequence" -> StopReason.END;
            case "max_tokens" -> StopReason.MAX_TOKENS;
            default -> StopReason.OTHER;
        };
        JsonObject counts = ProtocolSupport.obj(o, "usage");
        Integer read = ProtocolSupport.tokenCount(counts, "cache_read_input_tokens");
        Integer write = ProtocolSupport.tokenCount(counts, "cache_creation_input_tokens");
        Usage usage = counts == null
                ? null
                : new Usage(
                        Usage.including(ProtocolSupport.tokenCount(counts, "input_tokens"), read, write),
                        ProtocolSupport.tokenCount(counts, "output_tokens"),
                        read,
                        write);
        String visible = text.toString();
        if (stop == StopReason.MAX_TOKENS && visible.isBlank() && calls.isEmpty()) {
            throw new LlmException(
                    LlmErrorKind.PARSE,
                    "Anthropic exhausted max_tokens without a visible response",
                    -1,
                    counts == null ? null : usage);
        }
        return new LlmResponse(visible, calls, stop, usage, calls.isEmpty() ? List.of() : thinking);
    }
}
