package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.diagnostics.DebugLog;
import dev.friendai.foundation.diagnostics.LogEntry;
import dev.friendai.foundation.diagnostics.LogKind;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class DebugLogObserverTest {
    @Test
    void droppedEventIsLogged() {
        DebugLog log = new DebugLog(50, 500, UnaryOperator.identity(), () -> 0L);
        DebugLogObserver observer = new DebugLogObserver(log);
        observer.onEventDropped(
                new BrainEvent.PlayerSaid(
                        UUID.fromString("00000000-0000-0000-0000-000000000002"), "Bob", "hi", BrainEvent.Source.CHAT),
                "guest cooldown");
        List<LogEntry> entries = log.after(0, 50);
        assertEquals(1, entries.size());
        assertEquals(LogKind.USER, entries.get(0).kind());
        assertEquals("dropped (guest cooldown): [Bob]: hi", entries.get(0).text());
    }

    @Test
    void actualDeliveryIsMarkedSeparatelyFromRawAssistantText() {
        DebugLog log = new DebugLog(50, 500, UnaryOperator.identity(), () -> 0L);
        DebugLogObserver observer = new DebugLogObserver(log);
        observer.onAssistantText("I might say this.");
        observer.onReply(new Caller(UUID.randomUUID(), "Alex", AccessLevel.OWNER), "I might say this.");

        List<LogEntry> entries = log.after(0, 50);
        assertEquals(
                List.of(LogKind.ASSISTANT, LogKind.ASSISTANT),
                entries.stream().map(LogEntry::kind).toList());
        assertEquals("I might say this.", entries.get(0).text());
        assertEquals("delivered: I might say this.", entries.get(1).text());
    }

    @Test
    void keyedLinesAndSuppressedRepliesAreMarked() {
        DebugLog log = new DebugLog(50, 500, UnaryOperator.identity(), () -> 0L);
        DebugLogObserver observer = new DebugLogObserver(log);
        observer.onDirectLine("friendai.agent.plan_queued");
        observer.onReplySuppressed("policy");

        List<LogEntry> entries = log.after(0, 50);
        assertEquals(
                List.of(LogKind.ASSISTANT, LogKind.ASSISTANT),
                entries.stream().map(LogEntry::kind).toList());
        assertEquals(
                "delivered line: friendai.agent.plan_queued", entries.get(0).text());
        assertEquals("reply suppressed: policy", entries.get(1).text());
    }

    @Test
    void aDroppedTaskEventKeepsItsTaskLogKind() {
        DebugLog log = new DebugLog(50, 500, UnaryOperator.identity(), () -> 0L);
        DebugLogObserver observer = new DebugLogObserver(log);
        observer.onEventDropped(new BrainEvent.TaskCancelled(3, "mine_blocks", "stopped"), "no model turn needed");

        LogEntry entry = log.after(0, 50).getFirst();
        assertEquals(LogKind.TASK, entry.kind());
        assertEquals("dropped (no model turn needed): [event] task #3 mine_blocks cancelled: stopped", entry.text());
    }

    @Test
    void requestAndResponseAreLogged() {
        DebugLog log = new DebugLog(50, 500, UnaryOperator.identity(), () -> 0L);
        DebugLogObserver observer = new DebugLogObserver(log);
        observer.onRequest(
                "system",
                List.of(dev.friendai.agent.llm.model.Message.user("hello")),
                List.of(new dev.friendai.agent.llm.model.ToolSpec("go_to", "walk", new JsonObject())));
        observer.onResponse(new dev.friendai.agent.llm.model.LlmResponse(
                "done",
                List.of(),
                dev.friendai.agent.llm.model.StopReason.END,
                new dev.friendai.agent.llm.model.Usage(10, 2)));
        List<LogEntry> entries = log.after(0, 50);
        assertEquals(
                List.of(LogKind.REQUEST, LogKind.RESPONSE),
                entries.stream().map(LogEntry::kind).toList());
        assertEquals(
                "request: system=6 chars; messages=USER hello; tools=[go_to]",
                entries.get(0).text());
        assertEquals(
                "reply: text=done; tools=[]; stop=END; usage=Usage[inputTokens=10, outputTokens=2, cacheReadTokens=null, cacheWriteTokens=null, reasoningTokens=null]",
                entries.get(1).text());
    }

    @Test
    void mapsEachCallbackToExpectedKind() {
        DebugLog log = new DebugLog(50, 500, UnaryOperator.identity(), () -> 0L);
        DebugLogObserver observer = new DebugLogObserver(log);
        ToolCall call = new ToolCall("c1", "go_to", new JsonObject(), "{\"x\":1}", null);

        observer.onEvent(new BrainEvent.PlayerSaid(
                UUID.fromString("00000000-0000-0000-0000-000000000001"), "Steve", "hi", BrainEvent.Source.CHAT));
        observer.onEvent(new BrainEvent.TaskFinished(1, "stay", true, "ok"));
        observer.onAssistantText("Hello");
        observer.onToolCall(call);
        observer.onToolResult(call, ToolResult.ok("went"));
        observer.onToolResult(call, ToolResult.error("blocked"));
        observer.onError(new IllegalStateException("boom"));

        List<LogEntry> entries = log.after(0, 50);
        assertEquals(
                List.of(
                        LogKind.USER,
                        LogKind.TASK,
                        LogKind.ASSISTANT,
                        LogKind.TOOL_CALL,
                        LogKind.TOOL_RESULT,
                        LogKind.TOOL_RESULT,
                        LogKind.ERROR),
                entries.stream().map(LogEntry::kind).toList());
        assertEquals("[Steve]: hi", entries.get(0).text());
        assertEquals("go_to {\"x\":1}", entries.get(3).text());
        assertEquals("go_to: went", entries.get(4).text());
        assertEquals("go_to: ERROR blocked", entries.get(5).text());
        assertEquals("java.lang.IllegalStateException: boom", entries.get(6).text());
    }
}
