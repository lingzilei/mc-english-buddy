package dev.friendai.client.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonParser;
import dev.friendai.agent.llm.protocol.AnthropicMessagesProtocol;
import dev.friendai.agent.llm.provider.ProviderRegistry;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.llm.http.HttpTransport;
import dev.friendai.testutil.MockHttpServer;
import java.net.http.HttpClient;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class ProviderModelControlsTest {
    @Test
    void connectionTestSendsTheSameValidatedProfileAsNormalRequests() throws Exception {
        try (var http = new MockHttpServer()) {
            String reply = """
                    {"content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn"}
                    """;
            http.enqueue(200, reply);
            http.enqueue(200, reply);
            var registry = ProviderRegistry.withBuiltins(
                    new HttpTransport(HttpClient.newHttpClient(), Duration.ofSeconds(5), 0, Duration.ofMillis(1)));
            var config = ServerConfig.defaults();
            var draft = config.profiles.get(config.activeProfile);
            draft.provider = "anthropic";
            draft.model = "claude-sonnet-5-5";
            draft.baseUrl = http.baseUrl();
            draft.apiKey = "fixture-key";
            draft.reasoningEffort = " MEDIUM ";
            draft.maxTokens = 64;

            ProviderModelControls.pendingClient(registry, draft, key -> null)
                    .testConnection()
                    .get();
            config.validate();
            new dev.friendai.llm.LlmClient(registry, config.toLlmProfile(key -> null))
                    .testConnection()
                    .get();

            var preview =
                    JsonParser.parseString(http.requests().getFirst().body()).getAsJsonObject();
            var saved = JsonParser.parseString(http.requests().getLast().body()).getAsJsonObject();
            assertEquals(
                    AnthropicMessagesProtocol.MIN_ADAPTIVE_MAX_TOKENS,
                    preview.get("max_tokens").getAsInt());
            assertEquals(
                    "medium",
                    preview.getAsJsonObject("output_config").get("effort").getAsString());
            assertFalse(preview.has("temperature"));
            assertEquals(saved, preview);
        }
    }
}
