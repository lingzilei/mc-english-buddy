package dev.friendai.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.provider.LlmProfile;
import dev.friendai.agent.llm.provider.ProviderRegistry;
import dev.friendai.agent.plan.LlmPlanner;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.llm.http.HttpTransport;
import dev.friendai.testutil.MockHttpServer;
import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LlmClientTest {
    private MockHttpServer server;
    private LlmClient client;

    @BeforeEach
    void setUp() {
        server = new MockHttpServer();
        client = client(0);
    }

    private LlmClient client(int retries) {
        HttpClient http =
                HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        ProviderRegistry registry = ProviderRegistry.withBuiltins(
                new HttpTransport(http, Duration.ofSeconds(5), retries, Duration.ofMillis(100)));
        return new LlmClient(registry, new LlmProfile("openai_compat", "m1", "k", server.baseUrl(), null, 0.7, 512));
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void completeBuildsRequestFromProfile() throws Exception {
        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"hi\"},\"finish_reason\":\"stop\"}]}");
        assertEquals(
                "hi",
                client.complete("SYS", List.of(Message.user("yo")), List.of())
                        .get()
                        .text());
        JsonObject body =
                JsonParser.parseString(server.requests().get(0).body()).getAsJsonObject();
        assertEquals("m1", body.get("model").getAsString());
        assertEquals(512, body.get("max_tokens").getAsInt());
        assertEquals(0.7, body.get("temperature").getAsDouble(), 1e-9);
    }

    @Test
    void claudeReceivesTheSelectedEffortThroughMessages() throws Exception {
        server.enqueue(200, """
                {"content":[{"type":"text","text":"What did you find?"}],"stop_reason":"end_turn"}
                """);

        assertEquals(
                "What did you find?",
                clientWithEffort("anthropic", "claude-sonnet-5-5")
                        .complete("SYS", List.of(Message.user("I found something.")), List.of())
                        .get()
                        .text());
        var request = server.requests().get(0);
        assertEquals("/messages", request.path());
        JsonObject body = JsonParser.parseString(request.body()).getAsJsonObject();
        assertTrue(body.has("output_config"), "The provider must receive the configured effort");
        assertEquals(
                "medium", body.getAsJsonObject("output_config").get("effort").getAsString());
        assertEquals("adaptive", body.getAsJsonObject("thinking").get("type").getAsString());
        assertFalse(body.has("temperature"));
    }

    @Test
    void solReceivesTheSelectedEffortThroughResponses() throws Exception {
        server.enqueue(200, """
                {"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"{}"}]}]}
                """);

        assertEquals(
                "{}",
                clientWithEffort("openai", "gpt-6.2-sol")
                        .completeJson("SYS", List.of(Message.user("Plan a confirmed task.")), 1)
                        .get()
                        .text());
        var request = server.requests().get(0);
        assertEquals("/responses", request.path());
        JsonObject body = JsonParser.parseString(request.body()).getAsJsonObject();
        assertTrue(body.has("reasoning"), "The provider must receive the configured effort");
        assertEquals("medium", body.getAsJsonObject("reasoning").get("effort").getAsString());
        assertFalse(body.get("store").getAsBoolean());
        assertFalse(body.has("temperature"));
        JsonObject directive = body.getAsJsonArray("input").get(0).getAsJsonObject();
        assertEquals("developer", directive.get("role").getAsString());
        assertTrue(directive.get("content").getAsString().contains("JSON"));
    }

    private LlmClient clientWithEffort(String provider, String model) {
        ProviderRegistry registry = ProviderRegistry.withBuiltins(
                new HttpTransport(HttpClient.newHttpClient(), Duration.ofSeconds(5), 0, Duration.ofMillis(1)));
        ServerConfig config = new Gson().fromJson("""
                {"profiles":{"main":{"provider":"%s","model":"%s","baseUrl":"%s",
                "apiKey":"env:TEST_API_KEY","temperature":0.7,"reasoningEffort":"medium"}}}
                """.formatted(provider, model, server.baseUrl()), ServerConfig.class);
        config.validate();
        return new LlmClient(registry, config.toLlmProfile(key -> "TEST_API_KEY".equals(key) ? "fixture-key" : null));
    }

    @Test
    void completeJsonEnablesJsonModeAndMultipliesOutputLimitSafely() throws Exception {
        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"{}\"},\"finish_reason\":\"stop\"}]}");
        client.completeJson("SYS", List.of(Message.user("plan")), 3).get();
        JsonObject body =
                JsonParser.parseString(server.requests().get(0).body()).getAsJsonObject();
        assertEquals(1536, body.get("max_tokens").getAsInt());
        assertEquals(
                "json_object",
                body.getAsJsonObject("response_format").get("type").getAsString());
    }

    @Test
    void completeJsonSaturatesOutputLimitInsteadOfOverflowing() throws Exception {
        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"{}\"},\"finish_reason\":\"stop\"}]}");
        client.completeJson("SYS", List.of(Message.user("plan")), Integer.MAX_VALUE)
                .get();
        JsonObject body =
                JsonParser.parseString(server.requests().get(0).body()).getAsJsonObject();
        assertEquals(Integer.MAX_VALUE, body.get("max_tokens").getAsInt());
    }

    @Test
    void testConnectionReportsToolCalling() throws Exception {
        server.enqueue(200, """
                {"choices":[{"message":{"content":null,"tool_calls":[
                  {"id":"c","type":"function","function":{"name":"ping","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""");
        assertEquals(
                UserMessage.of("friendai.config.test.ok_tools"),
                client.testConnection().get());
    }

    @Test
    void testConnectionReportsText() throws Exception {
        server.enqueue(200, "{\"choices\":[{\"message\":{\"content\":\"pong\"},\"finish_reason\":\"stop\"}]}");
        assertEquals(
                UserMessage.of("friendai.config.test.ok_text"),
                client.testConnection().get());
    }

    @Test
    void testConnectionReportsError() {
        server.enqueue(401, "{}");
        ExecutionException e = org.junit.jupiter.api.Assertions.assertThrows(
                ExecutionException.class, () -> client.testConnection().get());
        assertEquals(LlmErrorKind.AUTH, ((LlmException) e.getCause()).kind());
    }

    @Test
    void plannerDeadlineAbortsTheOldHttpResponseAndUsesTheRetry() throws Exception {
        var abandoned = slowResponse(200);
        server.enqueue(200, """
                {"choices":[{"message":{"content":"{\\"rationale\\":\\"retry\\",\\"steps\\":[{\\"tool\\":\\"jump\\"}]}"},"finish_reason":"stop"}]}
                """);
        LlmPlanner planner = new LlmPlanner(() -> client, text -> text, 1, 12, 8192, 49152);

        assertEquals(
                "retry",
                planner.propose(plannerInput()).get(5, TimeUnit.SECONDS).rationale());
        assertAborted(abandoned);
        assertEquals(2, server.requests().size());
    }

    @Test
    void stoppingThePlannerAbortsTheActiveHttpRetryAndSendsNoFurtherAttempt() throws Exception {
        server.enqueue(503, "{}");
        var activeRetry = slowResponse(503);
        server.enqueue(503, "{}");
        LlmClient retryingClient = client(2);
        LlmPlanner planner = new LlmPlanner(() -> retryingClient, text -> text, 7, 12, 8192, 49152);
        var proposal = planner.propose(plannerInput());
        assertTrue(awaitRequests(2, Duration.ofSeconds(3)), "the retry must reach the provider before stop");

        assertTrue(proposal.cancel(true));

        assertAborted(activeRetry);
        assertFalse(awaitRequests(3, Duration.ofMillis(500)), "a stopped planner sends no further request");
    }

    private CompletableFuture<Void> slowResponse(int status) {
        return server.enqueueStreamDelayed(status, Collections.nCopies(32, " ".repeat(8192)), 100);
    }

    private static void assertAborted(CompletableFuture<Void> response) {
        var failure = assertThrows(ExecutionException.class, () -> response.get(5, TimeUnit.SECONDS));
        assertInstanceOf(IOException.class, failure.getCause(), "the provider must observe the closed exchange");
    }

    private boolean awaitRequests(int count, Duration window) throws InterruptedException {
        long deadline = System.nanoTime() + window.toNanos();
        while (server.requests().size() < count && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        return server.requests().size() >= count;
    }

    private static PlannerInput plannerInput() {
        Goal goal = new Goal(1, "hop", List.of(), GoalStatus.ACTIVE, 0, 0, List.of(), 0, false);
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        return new PlannerInput(
                goal, "", "", "", Optional.empty(), List.of(), "", Map.of("jump", schema), Set.of("jump"));
    }
}
