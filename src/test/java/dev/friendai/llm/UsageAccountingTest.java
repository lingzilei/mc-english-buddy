package dev.friendai.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.provider.LlmProfile;
import dev.friendai.agent.llm.provider.ProviderRegistry;
import dev.friendai.agent.turn.DebugLogObserver;
import dev.friendai.foundation.diagnostics.LogFilter;
import dev.friendai.foundation.diagnostics.LogJson;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogPipeline;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.foundation.diagnostics.LogSettings;
import dev.friendai.infrastructure.llm.HttpStreamingTransport;
import dev.friendai.llm.http.HttpTransport;
import dev.friendai.testutil.MockHttpServer;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class UsageAccountingTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(6);

    @Test
    void anthropicIncludesCacheReadsAndWritesInTotalInput() throws Exception {
        try (MockHttpServer server = new MockHttpServer()) {
            server.enqueue(200, fixture("anthropic.json"));
            var response = client(server, "anthropic")
                    .complete("fixture", List.of(Message.user("hi")), List.of())
                    .get(6, TimeUnit.SECONDS);
            assertEquals(1280, response.usage().inputTokens());
            assertEquals(1000, response.usage().cacheReadTokens());
            assertEquals(250, response.usage().cacheWriteTokens());
        }
    }

    @Test
    void aStreamWithoutUsageDoesNotReportInventedZeroes() throws Exception {
        try (MockHttpServer server = new MockHttpServer()) {
            server.enqueueStream(
                    200,
                    List.of("data: {\"choices\":[{\"delta\":{\"content\":\"fixture\"}}]}\n\n", "data: [DONE]\n\n"));
            var response = client(server, "openai_compat")
                    .completeStreaming("fixture", List.of(Message.user("hi")), List.of(), delta -> {})
                    .get(6, TimeUnit.SECONDS);
            assertNull(response.usage());
        }
    }

    @Test
    void streamedUsageIsCountedOnceWithItsRequestAndTrace() throws Exception {
        try (MockHttpServer server = new MockHttpServer()) {
            server.enqueueStream(200, List.of(fixture("openai-chat.sse")));
            var log = new SessionLog();
            client(server, "openai_compat")
                    .completeStreaming(
                            "fixture prompt",
                            List.of(Message.user("你好")),
                            List.of(new ToolSpec("look", "fixture tool", null)),
                            delta -> {},
                            log.request("ACTION"))
                    .get(6, TimeUnit.SECONDS);
            LogRecord record = log.nextUsage();
            var data = record.data();
            assertEquals("trace-fixture", data.get("trace"));
            assertEquals("31", data.get("request"));
            assertEquals("1", data.get("attempt"));
            assertEquals("stream", data.get("transport"));
            assertEquals("openai_compat", data.get("provider"));
            assertEquals("fixture-model", data.get("model"));
            assertEquals("ACTION", data.get("route"));
            assertEquals("1", data.get("toolCount"));
            assertEquals("2000", data.get("inputTokens"));
            assertEquals("30", data.get("outputTokens"));
            assertEquals("1024", data.get("cacheReadTokens"));
            assertEquals("12", data.get("reasoningTokens"));
            assertEquals(4L, record.turn());
            assertEquals("session-fixture", record.session());
            assertEquals(
                    Integer.toString(server.requests().getFirst().body().getBytes(StandardCharsets.UTF_8).length),
                    data.get("requestBytes"));
            String line = LogJson.encode(record);
            assertTrue(JsonParser.parseString(line)
                    .getAsJsonObject()
                    .getAsJsonObject("data")
                    .get("cacheWriteTokens")
                    .isJsonNull());
            assertTrue(!line.contains("fixture prompt")
                    && !line.contains("fixture-key")
                    && !line.contains("Fixture reply"));
            assertTrue(!new LogFilter(null, Set.of(), "", 0L, 0L, "absent text").accepts(record));
            assertNull(log.events.poll());
        }
    }

    @Test
    void jsonResponsesCountRetryAndBilledResponseSeparately() throws Exception {
        try (MockHttpServer server = new MockHttpServer()) {
            server.enqueue(500, "{}");
            server.enqueue(200, fixture("openai-responses.json"));
            var log = new SessionLog();
            client(server, "openai")
                    .completeJson("fixture", List.of(Message.user("hi")), 1, log.request("PLANNER"))
                    .get(6, TimeUnit.SECONDS);
            var failed = log.nextUsage().data();
            var paid = log.nextUsage().data();
            assertEquals("PLANNER", paid.get("route"));
            assertEquals("json", paid.get("transport"));
            assertEquals("31", failed.get("request"));
            assertEquals(failed.get("request"), paid.get("request"));
            assertEquals("1", failed.get("attempt"));
            assertEquals("2", paid.get("attempt"));
            assertNull(failed.get("inputTokens"));
            assertEquals("0", paid.get("toolCount"));
            assertEquals("2000", paid.get("inputTokens"));
            assertEquals("30", paid.get("outputTokens"));
            assertEquals("1024", paid.get("cacheReadTokens"));
            assertEquals("12", paid.get("reasoningTokens"));
            assertNull(log.events.poll());
        }
    }

    @Test
    void refusedStreamAndOrdinaryFallbackShareTheDialogueRequest() throws Exception {
        try (MockHttpServer server = new MockHttpServer()) {
            server.enqueue(400, "{}");
            server.enqueue(200, """
                    {"choices":[{"message":{"content":"Fixture reply"},"finish_reason":"stop"}],
                     "usage":{"prompt_tokens":81,"completion_tokens":8,"prompt_tokens_details":{"cached_tokens":0}}}""");
            var log = new SessionLog();
            client(server, "openai_compat")
                    .completeStreaming(
                            "fixture", List.of(Message.user("hi")), List.of(), delta -> {}, log.request("CHAT"))
                    .get(6, TimeUnit.SECONDS);
            var refused = log.nextUsage().data();
            var fallback = log.nextUsage().data();
            assertEquals("31", refused.get("request"));
            assertEquals(refused.get("request"), fallback.get("request"));
            assertEquals("CHAT", fallback.get("route"));
            assertEquals("stream", refused.get("transport"));
            assertEquals("json", fallback.get("transport"));
            assertNull(refused.get("inputTokens"));
            assertEquals("81", fallback.get("inputTokens"));
            assertEquals("0", fallback.get("cacheReadTokens"));
            assertNull(log.events.poll());
        }
    }

    private static final class SessionLog {
        final LinkedBlockingQueue<LogRecord> events = new LinkedBlockingQueue<>();
        final LogSettings settings = new LogSettings(LogLevel.INFO, Set.of(), 1_000_000, 2_000_000, 1, 1, false);
        final LogPipeline pipeline = new LogPipeline(null, () -> settings, text -> text, record -> {
            if ("llm.usage".equals(record.event())) events.add(record);
        });
        final DebugLogObserver observer =
                new DebugLogObserver(new UUID(0L, 1L), new UUID(0L, 2L), "session-fixture", pipeline, "trace-fixture");

        RequestTelemetry request(String route) {
            observer.onTurnStart(4);
            return new RequestTelemetry(
                    31,
                    4,
                    1,
                    attempt -> observer.onRequestAttempt(31, 4, attempt),
                    usage -> observer.onRequestUsage(31, 4, route, usage));
        }

        LogRecord nextUsage() throws InterruptedException {
            return java.util.Objects.requireNonNull(events.poll(2, TimeUnit.SECONDS), "expected llm.usage");
        }
    }

    private static LlmClient client(MockHttpServer server, String provider) {
        HttpClient http = HttpClient.newHttpClient();
        HttpTransport transport = new HttpTransport(http, TIMEOUT, 1, Duration.ofMillis(5));
        LlmProfile profile = new LlmProfile(provider, "fixture-model", "fixture-key", server.baseUrl(), null, 0.2, 256);
        return new LlmClient(
                ProviderRegistry.withBuiltins(transport), profile, new HttpStreamingTransport(http, TIMEOUT));
    }

    private static String fixture(String name) throws IOException {
        try (var data = UsageAccountingTest.class.getResourceAsStream("/usage/" + name)) {
            return new String(java.util.Objects.requireNonNull(data, name).readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
