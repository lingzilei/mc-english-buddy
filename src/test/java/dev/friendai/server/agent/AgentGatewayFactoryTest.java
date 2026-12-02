package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.stream.StreamingLlmGateway;
import dev.friendai.agent.turn.ErrorMessages;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.testutil.MockHttpServer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class AgentGatewayFactoryTest {
    @Test
    void dialogueStreamAndFallbackShareTheConfiguredDeadline() {
        try (var server = new MockHttpServer()) {
            var config = ServerConfig.defaults();
            config.brain.requestTimeoutSec = 2;
            config.agent.dialogue = "chat";
            var profile = new ServerConfig.ProfileConfig();
            profile.provider = "openai_compat";
            profile.baseUrl = server.baseUrl();
            profile.model = "dialogue-test";
            profile.apiKey = "synthetic";
            config.profiles.put("chat", profile);
            config.profiles.put("main", profile);
            server.enqueueStreamDelayed(200, List.of(": no reply\n\n"), 700);
            server.enqueueDelayed(200, """
                    {"choices":[{"message":{"content":"Too late"},"finish_reason":"stop"}]}
                    """.getBytes(StandardCharsets.UTF_8), 1700);
            var factory = new AgentGatewayFactory();
            factory.reload(config);
            var session = new CompanionSession(UUID.randomUUID(), new MemoryBook());
            var dialogue = assertInstanceOf(StreamingLlmGateway.class, factory.dialogue(session));
            var answer = dialogue.completeStreaming(
                    "You are Max.", List.of(Message.user("Hi Max!")), List.of(), ignored -> {});
            var failure = assertThrows(ExecutionException.class, () -> answer.get(5, TimeUnit.SECONDS));
            assertEquals(
                    "friendai.error.llm.timeout", ErrorMessages.forUser(failure).key());
            assertEquals(2, server.requests().size(), "the fallback began inside the original deadline");
        }
    }
}
