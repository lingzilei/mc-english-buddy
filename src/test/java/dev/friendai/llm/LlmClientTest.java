package dev.friendai.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.provider.LlmProfile;
import dev.friendai.agent.llm.provider.ProviderRegistry;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.llm.http.HttpTransport;
import dev.friendai.testutil.MockHttpServer;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LlmClientTest {
    private MockHttpServer server;
    private LlmClient client;

    @BeforeEach
    void setUp() {
        server = new MockHttpServer();
        ProviderRegistry registry = ProviderRegistry.withBuiltins(
                new HttpTransport(HttpClient.newHttpClient(), Duration.ofSeconds(5), 0, Duration.ofMillis(1)));
        client = new LlmClient(registry, new LlmProfile("openai_compat", "m1", "k", server.baseUrl(), null, 0.7, 512));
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
}
