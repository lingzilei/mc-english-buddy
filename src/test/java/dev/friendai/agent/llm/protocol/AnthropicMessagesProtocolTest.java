package dev.friendai.agent.llm.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmRequest;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.SystemPrompt;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.llm.provider.AuthStyle;
import dev.friendai.agent.llm.provider.Endpoint;
import dev.friendai.llm.http.HttpTransport;
import dev.friendai.testutil.MockHttpServer;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnthropicMessagesProtocolTest {
    private final AnthropicMessagesProtocol protocol = new AnthropicMessagesProtocol(
            new HttpTransport(HttpClient.newHttpClient(), Duration.ofSeconds(5), 0, Duration.ofMillis(1)));

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private static LlmRequest request(List<Message> messages, List<ToolSpec> tools) {
        return new LlmRequest("claude-x", "SYS", messages, tools, null, 1024);
    }

    private static LlmRequest split(String stable, String volatileText) {
        return new LlmRequest(
                "claude-x",
                new SystemPrompt(stable, volatileText),
                List.of(Message.user("hi")),
                List.of(),
                null,
                1024,
                false,
                dev.friendai.agent.llm.RequestTelemetry.NONE);
    }

    @Test
    void toWireSystemTopLevelAndMaxTokensRequired() {
        JsonObject schema = json("{\"type\":\"object\",\"properties\":{}}");
        JsonObject w = protocol.toWire(
                request(List.of(Message.user("hi")), List.of(new ToolSpec("stay", "Stay put", schema))));
        assertEquals("SYS", w.get("system").getAsString());
        assertEquals(1024, w.get("max_tokens").getAsInt());
        assertFalse(w.has("response_format"));
        assertFalse(w.has("output_format"));
        JsonObject t = w.getAsJsonArray("tools").get(0).getAsJsonObject();
        assertEquals("stay", t.get("name").getAsString());
        assertEquals("Stay put", t.get("description").getAsString());
        assertEquals(schema, t.getAsJsonObject("input_schema"));
    }

    @Test
    void ignoresJsonObjectRequestBecauseAnthropicHasNoJsonMode() {
        LlmRequest request = new LlmRequest("claude-x", "SYS", List.of(), List.of(), null, 1024, true);
        JsonObject wire = protocol.toWire(request);
        assertFalse(wire.has("response_format"));
        assertFalse(wire.has("output_format"));
    }

    @Test
    void toWireAssistantBlocks() {
        ToolCall ok = new ToolCall("a", "go_to", json("{\"x\":1}"), "{\"x\":1}", null);
        ToolCall malformed = new ToolCall("b", "stay", null, "{bad", null);
        JsonObject w = protocol.toWire(request(
                List.of(Message.user("go"), Message.assistant("On it", List.of(ok, malformed))), List.of()));
        JsonArray content =
                w.getAsJsonArray("messages").get(1).getAsJsonObject().getAsJsonArray("content");
        assertEquals("text", content.get(0).getAsJsonObject().get("type").getAsString());
        JsonObject use = content.get(1).getAsJsonObject();
        assertEquals("tool_use", use.get("type").getAsString());
        assertEquals("a", use.get("id").getAsString());
        assertEquals(1, use.getAsJsonObject("input").get("x").getAsInt());
        assertEquals(new JsonObject(), content.get(2).getAsJsonObject().getAsJsonObject("input"));
    }

    @Test
    void mergesConsecutiveToolResultsIntoOneUserMessage() {
        ToolCall a = new ToolCall("a", "x", new JsonObject(), "{}", null);
        ToolCall b = new ToolCall("b", "y", new JsonObject(), "{}", null);
        JsonObject w = protocol.toWire(request(
                List.of(
                        Message.user("go"), Message.assistant("", List.of(a, b)),
                        Message.toolResult("a", "x", "1"), Message.toolResult("b", "y", "2")),
                List.of()));
        JsonArray messages = w.getAsJsonArray("messages");
        assertEquals(3, messages.size());
        JsonArray results = messages.get(2).getAsJsonObject().getAsJsonArray("content");
        assertEquals("user", messages.get(2).getAsJsonObject().get("role").getAsString());
        assertEquals(2, results.size());
        assertEquals("tool_result", results.get(0).getAsJsonObject().get("type").getAsString());
        assertEquals("a", results.get(0).getAsJsonObject().get("tool_use_id").getAsString());
        assertEquals("b", results.get(1).getAsJsonObject().get("tool_use_id").getAsString());
    }

    @Test
    void mergesConsecutiveUserMessages() {
        ToolCall a = new ToolCall("a", "x", new JsonObject(), "{}", null);
        JsonObject w = protocol.toWire(request(
                List.of(
                        Message.user("go"), Message.assistant("", List.of(a)),
                        Message.toolResult("a", "x", "1"), Message.user("[event] done")),
                List.of()));
        JsonArray messages = w.getAsJsonArray("messages");
        assertEquals(3, messages.size());
        JsonArray content = messages.get(2).getAsJsonObject().getAsJsonArray("content");
        assertEquals("tool_result", content.get(0).getAsJsonObject().get("type").getAsString());
        assertEquals("text", content.get(1).getAsJsonObject().get("type").getAsString());
        assertEquals(
                "[event] done", content.get(1).getAsJsonObject().get("text").getAsString());
    }

    @Test
    void aSplitPromptCarriesOneCacheBreakpointAtTheEndOfTheStableText() {
        JsonArray system = protocol.toWire(split("STABLE", "VOLATILE")).getAsJsonArray("system");
        assertEquals(2, system.size());
        JsonObject stable = system.get(0).getAsJsonObject();
        assertEquals("STABLE", stable.get("text").getAsString());
        assertEquals(
                "ephemeral", stable.getAsJsonObject("cache_control").get("type").getAsString());
        JsonObject volatileText = system.get(1).getAsJsonObject();
        assertEquals("VOLATILE", volatileText.get("text").getAsString());
        assertFalse(volatileText.has("cache_control"));
    }

    @Test
    void aPromptWithNoStableTextKeepsThePlainStringForm() {
        JsonObject wire = protocol.toWire(split("", "VOLATILE"));
        assertEquals("VOLATILE", wire.get("system").getAsString());
    }

    @Test
    void fromWireReadsTheCacheTokenCounters() {
        LlmResponse r = protocol.fromWire(json("""
                {"stop_reason":"end_turn","content":[{"type":"text","text":"ok"}],
                 "usage":{"input_tokens":30,"output_tokens":8,
                          "cache_read_input_tokens":1000,"cache_creation_input_tokens":250}}"""));
        assertEquals(new Usage(1280, 8, 1000, 250), r.usage());
    }

    @Test
    void fromWireTextAndToolUse() {
        LlmResponse r = protocol.fromWire(json("""
                {"stop_reason":"tool_use","content":[{"type":"text","text":"Mining"},
                 {"type":"tool_use","id":"t1","name":"mine_blocks","input":{"count":10}}],
                 "usage":{"input_tokens":7,"output_tokens":8}}"""));
        assertEquals("Mining", r.text());
        assertEquals(StopReason.TOOL_USE, r.stopReason());
        assertEquals(10, r.toolCalls().get(0).arguments().get("count").getAsInt());
        assertEquals(
                StopReason.END,
                protocol.fromWire(json("{\"stop_reason\":\"end_turn\",\"content\":[]}"))
                        .stopReason());
        assertEquals(
                StopReason.MAX_TOKENS,
                protocol.fromWire(
                                json(
                                        "{\"stop_reason\":\"max_tokens\",\"content\":[{\"type\":\"text\",\"text\":\"Partial reply\"}]}"))
                        .stopReason());
    }

    @Test
    void aMalformedInputValueIsKeptForTheRegistryToRefuse() {
        LlmResponse r = protocol.fromWire(json("""
                {"stop_reason":"tool_use","content":[
                 {"type":"tool_use","id":"t1","name":"stop","input":"all"},
                 {"type":"tool_use","id":"t2","name":"stay"}]}"""));
        assertNull(r.toolCalls().get(0).arguments());
        assertEquals("\"all\"", r.toolCalls().get(0).rawArguments());
        assertEquals(new JsonObject(), r.toolCalls().get(1).arguments(), "an absent input is a valid empty call");
    }

    @Test
    void aNamelessToolUseIsCarriedUnderThePlaceholderName() {
        LlmResponse r = protocol.fromWire(json("""
                {"stop_reason":"tool_use","content":[
                 {"type":"tool_use","id":"u1","input":{}},
                 {"type":"tool_use","id":"t2","name":"stay","input":{}}]}"""));
        assertEquals(ToolCall.UNNAMED, r.toolCalls().get(0).name());
        assertEquals("u1", r.toolCalls().get(0).id());
        assertEquals("stay", r.toolCalls().get(1).name(), "a named sibling keeps its name");
    }

    @Test
    void sendsAnthropicVersionHeader() throws Exception {
        try (MockHttpServer server = new MockHttpServer()) {
            server.enqueue(200, "{\"stop_reason\":\"end_turn\",\"content\":[]}");
            Endpoint endpoint = new Endpoint(server.baseUrl(), "k", AuthStyle.X_API_KEY);
            protocol.complete(endpoint, request(List.of(Message.user("hi")), List.of()))
                    .get();
            MockHttpServer.RecordedRequest r = server.requests().get(0);
            assertEquals("/messages", r.path());
            assertEquals("2023-06-01", r.header("anthropic-version"));
            assertEquals("thinking-binding-controls-2026-08-01", r.header("anthropic-beta"));
            assertEquals("k", r.header("x-api-key"));
        }
    }

    @Test
    void thinkingAndVisibleTextShareTheOutputBudget() {
        var messages = List.of(Message.user("go"));
        var tool = new ToolSpec("stay", "Stay put", new JsonObject());
        var system = SystemPrompt.of("SYS");
        var telemetry = dev.friendai.agent.llm.RequestTelemetry.NONE;
        JsonObject action = protocol.toWire(
                new LlmRequest("claude-x", system, messages, List.of(tool), null, 512, false, telemetry, "high"));
        assertEquals("adaptive", action.getAsJsonObject("thinking").get("type").getAsString());
        assertEquals(
                "drop_block",
                action.getAsJsonObject("thinking")
                        .getAsJsonObject("block_binding")
                        .get("prefix_mismatch_behavior")
                        .getAsString());
        assertEquals(
                "high", action.getAsJsonObject("output_config").get("effort").getAsString());
        assertEquals(512, action.get("max_tokens").getAsInt(), "the wire uses the caller’s validated budget");

        JsonObject dialogue = protocol.toWire(
                new LlmRequest("claude-x", system, messages, List.of(), null, 512, false, telemetry, "high"));
        assertEquals(
                "adaptive", dialogue.getAsJsonObject("thinking").get("type").getAsString());
        assertEquals(512, dialogue.get("max_tokens").getAsInt());
    }

    @Test
    void aThinkingOnlyTruncationIsReportedAsAProviderFailure() {
        var failure = org.junit.jupiter.api.Assertions.assertThrows(
                dev.friendai.agent.llm.model.LlmException.class, () -> protocol.fromWire(json("""
                        {"content":[{"type":"thinking","thinking":"..."}],"stop_reason":"max_tokens",
                         "usage":{"input_tokens":17,"output_tokens":8192,"cache_read_input_tokens":23}}
                        """)));
        assertEquals(new Usage(40, 8192, 23, null), failure.usage());
    }

    @Test
    void sendsSignedThinkingUnmodifiedAlongsideTheCorrespondingToolCallAndResult() throws Exception {
        try (var server = new MockHttpServer()) {
            var endpoint = new Endpoint(server.baseUrl(), "synthetic", AuthStyle.X_API_KEY);
            var content = json("""
                    {"stop_reason":"tool_use","content":[
                      {"type":"thinking","thinking":"","signature":"first"},
                      {"type":"tool_use","id":"a","name":"stay","input":{}},
                      {"type":"redacted_thinking","data":"opaque"},
                      {"type":"thinking","thinking":"progress","signature":"second"},
                      {"type":"tool_use","id":"b","name":"stay","input":{}}]}
                    """);
            server.enqueue(200, content.toString());
            server.enqueue(200, """
                    {"stop_reason":"end_turn","content":[{"type":"text","text":"I stayed."}]}
                    """);
            var tool = new ToolSpec("stay", "Stay put", new JsonObject());
            var prompt = SystemPrompt.of("SYS");
            var telemetry = dev.friendai.agent.llm.RequestTelemetry.NONE;
            var line = Message.user("Stay.");
            var first = protocol.complete(
                            endpoint,
                            new LlmRequest(
                                    "claude-sonnet-5-5",
                                    prompt,
                                    List.of(line),
                                    List.of(tool),
                                    0.7,
                                    1024,
                                    false,
                                    telemetry,
                                    "high"))
                    .get(5, java.util.concurrent.TimeUnit.SECONDS);
            var memory = new dev.friendai.agent.turn.ConversationMemory(8);
            memory.add(line);
            var assistant = Message.assistant("A claim the tool did not confirm.", first.toolCalls(), first.thinking());
            memory.add(assistant);
            memory.amendText(assistant, "[silent]");
            memory.add(Message.toolResult("a", "stay", "ok"));
            memory.add(Message.toolResult("b", "stay", "ok"));
            var second = protocol.complete(
                            endpoint,
                            new LlmRequest(
                                    "claude-sonnet-5-5",
                                    prompt,
                                    memory.snapshot(),
                                    List.of(tool),
                                    0.7,
                                    1024,
                                    false,
                                    telemetry,
                                    "high"))
                    .get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("I stayed.", second.text());
            var wire = json(server.requests().getLast().body());
            assertFalse(wire.has("temperature"));
            assertEquals(
                    "adaptive", wire.getAsJsonObject("thinking").get("type").getAsString());
            var messages = wire.getAsJsonArray("messages");
            var echoed = messages.get(1).getAsJsonObject().getAsJsonArray("content");
            var expected = new JsonArray();
            var signed = content.getAsJsonArray("content");
            expected.add(signed.get(0));
            expected.add(json("{\"type\":\"text\",\"text\":\"[silent]\"}"));
            for (int index = 1; index < signed.size(); index++) expected.add(signed.get(index));
            assertEquals(expected, echoed);
            assertEquals(
                    2,
                    messages.get(2).getAsJsonObject().getAsJsonArray("content").size());
        }
    }
}
