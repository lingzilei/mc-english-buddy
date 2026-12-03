package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.stream.StreamingLlmGateway;
import dev.friendai.agent.turn.ErrorMessages;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.infrastructure.config.ConfigStores;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.testutil.MockHttpServer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentGatewayFactoryTest {
    @TempDir
    Path directory;

    @Test
    void eventGatewayUsesTheNamedModelsRequestAndDisappearsOnReload() throws Exception {
        try (var server = new MockHttpServer()) {
            var config = ServerConfig.defaults();
            var profile = new ServerConfig.ProfileConfig();
            profile.provider = "openai_compat";
            profile.baseUrl = server.baseUrl();
            profile.model = "event-test";
            profile.apiKey = "synthetic";
            config.profiles.put("alerts", profile);
            config.agent.events = "alerts";
            var factory = new AgentGatewayFactory();
            var session = new CompanionSession(UUID.randomUUID(), new MemoryBook());
            server.enqueue(200, """
                    {"choices":[{"message":{"content":"The furnace is ready."},"finish_reason":"stop"}]}
                    """);
            factory.reload(config);

            var reply = factory.events(session)
                    .complete("You are Max.", List.of(Message.user("The furnace finished.")), List.of())
                    .get(5, TimeUnit.SECONDS);

            assertEquals("The furnace is ready.", reply.text());
            var payload =
                    JsonParser.parseString(server.requests().getFirst().body()).getAsJsonObject();
            assertEquals("event-test", payload.get("model").getAsString());

            config.agent.events = "missing";
            config.validate();
            factory.reload(config);
            assertNull(factory.events(session));

            config.agent.events = null;
            factory.reload(config);
            assertNull(factory.events(session));
        }
    }

    @Test
    void importedAndRenamedCoachProfileStillUsesItsOwnModel() throws Exception {
        try (var server = new MockHttpServer()) {
            var saved = ServerConfig.defaults();
            saved.profiles.put("main", coachFixture(server, "work-model"));
            saved.profiles.put("budget", coachFixture(server, "coach-model"));
            saved.coach.profile = "budget";
            var gson = new Gson();
            var imported = ServerConfig.defaults();
            imported.adoptImported(gson.fromJson(gson.toJson(saved), ServerConfig.class));
            imported.validate();
            assertCoachModel(server, imported, "coach-model");

            imported.activeProfile = "budget";
            imported.renameProfile("budget", "guide");
            imported.activeProfile = "main";
            imported.validate();
            assertCoachModel(server, imported, "coach-model");
        }
    }

    @Test
    void migratedCoachProfileUsesWorkTemporarilyAndItsOwnModelOnceAdded() throws Exception {
        try (var server = new MockHttpServer()) {
            Path path = directory.resolve("server.json");
            Files.writeString(path, """
                    {"version":26,"activeProfile":"main","profiles":{"main":{}},"coach":{"profile":"budget"}}
                    """);
            var store = ConfigStores.server(path);
            var migrated = store.load();
            migrated.profiles.put("main", coachFixture(server, "work-model"));
            assertCoachModel(server, migrated, "work-model");

            migrated.profiles.put("budget", coachFixture(server, "coach-model"));
            migrated.validate();
            assertCoachModel(server, migrated, "coach-model");
        }
    }

    private static ServerConfig.ProfileConfig coachFixture(MockHttpServer server, String model) {
        var profile = new ServerConfig.ProfileConfig();
        profile.provider = "openai_compat";
        profile.baseUrl = server.baseUrl();
        profile.model = model;
        profile.apiKey = "synthetic";
        return profile;
    }

    private static void assertCoachModel(MockHttpServer server, ServerConfig config, String expectedModel)
            throws Exception {
        var factory = new AgentGatewayFactory();
        factory.reload(config);
        server.enqueue(200, """
                {"choices":[{"message":{"content":"Good work."},"finish_reason":"stop"}]}
                """);
        var session = new CompanionSession(UUID.randomUUID(), new MemoryBook());
        var reply = factory.coach(session)
                .complete("You are Max.", List.of(Message.user("Offer a tip about our progress.")), List.of())
                .get(5, TimeUnit.SECONDS);

        assertEquals("Good work.", reply.text());
        var payload = JsonParser.parseString(server.requests().getLast().body()).getAsJsonObject();
        assertEquals(expectedModel, payload.get("model").getAsString());
    }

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
