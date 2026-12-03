package dev.friendai.infrastructure.config;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.provider.RoutingRule;
import dev.friendai.foundation.persistence.ProtectedConfigException;
import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigStoresTest {
    @TempDir
    Path dir;

    @Test
    void addsOwnerRemoteContactAndCompanionHungerToServer26() throws IOException {
        Path previous = dir.resolve("server-26.json");
        Files.writeString(previous, """
                {"version":26,"companion":{"hungerEnabled":false},"chat":{"hearingRadius":256}}
                """);
        ServerConfig loaded = ConfigStores.server(previous).load();
        assertTrue(loaded.chat.ownerRemote);
        assertEquals(256, loaded.chat.hearingRadius);
        assertFalse(loaded.companion.hungerEnabled);
        assertTrue(json(previous).getAsJsonObject("chat").get("ownerRemote").getAsBoolean());
        assertEquals(ServerConfig.VERSION, json(previous).get("version").getAsInt());
    }

    @Test
    void upgradesBothVoiceSchemasWithoutOverwritingPlayerSettings() throws IOException {
        Path server = dir.resolve("server-voice.json");
        String oldServer = """
                {"version":23,"companion":{"language":"en","future":true},"chat":{"hearingRadius":200}}
                """;
        Files.writeString(server, oldServer);
        Path client = dir.resolve("client-voice.json");
        String oldClient = """
                {"version":11,"voice":{"stt":{"provider":"openai","language":"zh"},
                "tts":{"enabled":true,"provider":"elevenlabs"}}}
                """;
        Files.writeString(client, oldClient);

        ServerConfig loaded = ConfigStores.server(server).load();
        assertEquals("en", loaded.companion.language);
        assertEquals(200, loaded.chat.hearingRadius);
        var clientConfig = ConfigStores.client(client).load();
        assertEquals("openai", clientConfig.voice.stt.provider);
        assertEquals("zh", clientConfig.voice.stt.language);
        assertEquals("elevenlabs", clientConfig.voice.tts.provider);
        assertTrue(clientConfig.voice.tts.enabled);
        var savedServer = JsonParser.parseString(Files.readString(server)).getAsJsonObject();
        assertEquals(ServerConfig.VERSION, savedServer.get("version").getAsInt());
        var companion = savedServer.getAsJsonObject("companion");
        assertEquals("", companion.get("hintLanguage").getAsString());
        assertTrue(companion.get("future").getAsBoolean());
        var savedClient = JsonParser.parseString(Files.readString(client)).getAsJsonObject();
        assertEquals(ClientConfig.CURRENT_VERSION, savedClient.get("version").getAsInt());
        var voice = savedClient.getAsJsonObject("voice");
        assertTrue(voice.getAsJsonObject("stt").get("keywords").getAsString().contains("Max"));
        assertEquals(
                "cedar",
                voice.getAsJsonObject("tts")
                        .getAsJsonObject("cloud")
                        .getAsJsonObject("openai_realtime")
                        .get("voice")
                        .getAsString());
        try (var files = Files.list(dir)) {
            var backups = files.filter(file -> file.toString().endsWith(".bak")).toList();
            assertEquals(2, backups.size());
            assertTrue(backups.stream()
                    .anyMatch(file -> file.getFileName().toString().contains(".v23.")));
            assertTrue(backups.stream()
                    .anyMatch(file -> file.getFileName().toString().contains(".v11.")));
        }
    }

    @Test
    void addsProactiveChatFrequencyWithoutOverridingSavedChatSettings() throws IOException {
        Path defaults = dir.resolve("chat-default.json");
        Files.writeString(defaults, """
                {"version":24,"chat":{"ambientSpeech":false,"hearingRadius":24,"extension":"kept"}}
                """);
        ServerConfig loaded = ConfigStores.server(defaults).load();
        assertEquals("chatty", loaded.chat.proactiveChatFrequency);
        assertFalse(loaded.chat.ambientSpeech);
        assertEquals(24, loaded.chat.hearingRadius);
        JsonObject saved = json(defaults);
        assertEquals(ServerConfig.VERSION, saved.get("version").getAsInt());
        assertEquals(
                "chatty",
                saved.getAsJsonObject("chat").get("proactiveChatFrequency").getAsString());
        assertEquals("kept", saved.getAsJsonObject("chat").get("extension").getAsString());

        Path custom = dir.resolve("chat-custom.json");
        Files.writeString(custom, """
                {"version":24,"chat":{"proactiveChatFrequency":"quiet"}}
                """);
        assertEquals("quiet", ConfigStores.server(custom).load().chat.proactiveChatFrequency);
        assertEquals(
                "quiet",
                json(custom)
                        .getAsJsonObject("chat")
                        .get("proactiveChatFrequency")
                        .getAsString());
    }

    @Test
    void addsTheDecisionReminderDelayToAnExistingServerConfig() throws IOException {
        Path file = dir.resolve("queue-reminder.json");
        Files.writeString(file, """
                {"version":25,"tasks":{"queueBlockedNoticeSec":45}}
                """);
        ServerConfig config = ConfigStores.server(file).load();
        assertEquals(45, config.tasks.queueBlockedNoticeSec);
        assertEquals(300, config.tasks.queueDecisionReminderSec);
        assertEquals(
                300,
                json(file)
                        .getAsJsonObject("tasks")
                        .get("queueDecisionReminderSec")
                        .getAsInt());
        config.tasks.queueDecisionReminderSec = 0;
        config.validate();
        assertEquals(1, config.tasks.queueDecisionReminderSec);
    }

    @Test
    void addsRespawnSettingsToVersion25AndPreservesExplicitValues() throws IOException {
        Path path = dir.resolve("existing-respawn.json");
        Files.writeString(path, """
                {"version":25,"companion":{"respawnDelaySec":11,"respawnThreatRadius":16,"extension":"kept"}}
                """);

        ConfigStores.server(path).load();

        JsonObject saved = json(path);
        assertEquals(ServerConfig.VERSION, saved.get("version").getAsInt());
        JsonObject companion = saved.getAsJsonObject("companion");
        assertEquals(11, companion.get("respawnDelaySec").getAsInt());
        assertEquals(16, companion.get("respawnThreatRadius").getAsInt());
        assertEquals(30, companion.get("respawnTimeoutSec").getAsInt());
        assertEquals(16, companion.get("respawnFallbackMaxRadius").getAsInt());
        assertEquals("kept", companion.get("extension").getAsString());
    }

    @Test
    void theRespawnDeadlineFallbackStaysARingAndNeverStricterThanTheThreatRadius() {
        ServerConfig config = ServerConfig.defaults();
        assertEquals(8, config.companion.respawnFallbackMinRadius);
        assertEquals(16, config.companion.respawnFallbackMaxRadius);
        assertEquals(6, config.companion.respawnFallbackThreatRadius);

        config.companion.respawnThreatRadius = 10;
        config.companion.respawnFallbackMaxRadius = 40;
        config.companion.respawnFallbackMinRadius = 50;
        config.companion.respawnFallbackThreatRadius = 20;
        var problems = config.validate();

        assertEquals(32, config.companion.respawnFallbackMaxRadius);
        assertEquals(32, config.companion.respawnFallbackMinRadius, "the inner edge cannot pass the outer one");
        assertEquals(10, config.companion.respawnFallbackThreatRadius, "relaxed is at most the regular radius");
        assertEquals(
                3,
                problems.stream()
                        .filter(problem -> problem.startsWith("companion.respawnFallback"))
                        .count());
    }

    @Test
    void validatesRespawnSettingsAndKeepsTheDeadlineAfterTheDelay() {
        ServerConfig config = ServerConfig.defaults();
        assertEquals(8, config.companion.respawnDelaySec);
        assertEquals(30, config.companion.respawnTimeoutSec);
        assertEquals(12, config.companion.respawnThreatRadius);

        config.companion.respawnDelaySec = 130;
        config.companion.respawnTimeoutSec = 3;
        config.companion.respawnThreatRadius = 100;
        var problems = config.validate();

        assertEquals(120, config.companion.respawnDelaySec);
        assertEquals(120, config.companion.respawnTimeoutSec);
        assertEquals(32, config.companion.respawnThreatRadius);
        assertEquals(
                3,
                problems.stream()
                        .filter(problem -> problem.startsWith("companion.respawn"))
                        .count());
    }

    @Test
    void validatesAllProactiveChatFrequencies() {
        ServerConfig config = ServerConfig.defaults();
        assertEquals("chatty", config.chat.proactiveChatFrequency);
        for (String frequency : List.of("quiet", "normal", "chatty")) {
            config.chat.proactiveChatFrequency = " " + frequency.toUpperCase(java.util.Locale.ROOT) + " ";
            assertTrue(config.validate().isEmpty());
            assertEquals(frequency, config.chat.proactiveChatFrequency);
        }
        for (String invalid : new String[] {null, "frequent"}) {
            config.chat.proactiveChatFrequency = invalid;
            assertTrue(config.validate().stream().anyMatch(problem -> problem.contains("chat.proactiveChatFrequency")));
            assertEquals("chatty", config.chat.proactiveChatFrequency);
        }
    }

    @Test
    void routingExtensionsSurviveUpgradeReorderSingleEditAndDeletion() throws IOException {
        Path path = dir.resolve("routing.json");
        Files.writeString(path, """
                {"version":14,"profiles":{"main":{"routing":[
                {"modelGlob":"first-*","protocol":"openai","extension":"A"},
                {"modelGlob":"second-*","protocol":"openai","extension":"B"}]}}}
                """);
        var store = ConfigStores.server(path);
        ServerConfig config = store.load();
        assertEquals("A", routing(path, 0).get("extension").getAsString());
        assertEquals("B", routing(path, 1).get("extension").getAsString());
        java.util.Collections.reverse(config.profiles.get("main").routing);
        store.save(config);
        assertEquals("B", routing(path, 0).get("extension").getAsString());
        config.profiles.get("main").routing.set(0, new RoutingRule("edited-*", "openai", null));
        store.save(config);
        assertEquals("B", routing(path, 0).get("extension").getAsString());
        config.profiles.get("main").routing.remove(0);
        store.save(config);
        assertEquals("first-*", routing(path, 0).get("modelGlob").getAsString());
        assertEquals("A", routing(path, 0).get("extension").getAsString());
        assertEquals(1, store.load().profiles.get("main").routing.size());
    }

    @Test
    void ambiguousEditsToArrayEntriesWithExtensionsRefuseToGuessTheirIdentity() throws IOException {
        Path path = dir.resolve("ambiguous-routing.json");
        Files.writeString(path, """
                {"version":16,"profiles":{"main":{"routing":[
                {"modelGlob":"first-*","protocol":"openai","extension":"A"},
                {"modelGlob":"second-*","protocol":"openai","extension":"B"}]}}}
                """);
        var store = ConfigStores.server(path);
        ServerConfig config = store.load();
        String original = Files.readString(path);
        config.profiles.get("main").routing.set(0, new RoutingRule("changed-a", "openai", null));
        config.profiles.get("main").routing.set(1, new RoutingRule("changed-b", "openai", null));
        assertThrows(ProtectedConfigException.class, () -> store.save(config));
        assertEquals(original, Files.readString(path));
    }

    private JsonObject routing(Path path, int index) throws IOException {
        return json(path)
                .getAsJsonObject("profiles")
                .getAsJsonObject("main")
                .getAsJsonArray("routing")
                .get(index)
                .getAsJsonObject();
    }

    private JsonObject json(Path path) throws IOException {
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    }

    @Test
    void schema18KeepsItsMemoryValuesAndGainsTheTranscriptDefaults() throws IOException {
        Path path = dir.resolve("server-18-memory.json");
        Files.writeString(path, "{\"version\":18,\"memory\":{\"enabled\":false,\"maxFactsPerPlayer\":12}}");
        ServerConfig config = ConfigStores.server(path).load();
        assertEquals(ServerConfig.VERSION, config.version);
        assertFalse(config.memory.enabled);
        assertEquals(12, config.memory.maxFactsPerPlayer);
        assertEquals(200, config.memory.transcriptMaxEntries);
        assertEquals(400, config.memory.transcriptMaxTextChars);
        assertEquals(7, config.memory.transcriptRetentionDays);
        assertEquals(90, config.memory.compactAtPercent);
        assertTrue(config.memory.compactionEnabled);
    }

    @Test
    void schema21GainsLexicalRetrievalOffAndKeepsEveryMemoryChoice() throws IOException {
        Path path = dir.resolve("server-21-memory.json");
        Files.writeString(path, """
                {"version":21,"memory":{"enabled":false,"maxFactsPerPlayer":12,"compactAtPercent":75},
                 "extension":{"kept":true}}
                """);
        var store = ConfigStores.server(path);
        ServerConfig config = store.load();

        assertEquals(ServerConfig.VERSION, config.version);
        assertEquals("off", config.memory.retrieval, "retrieval is off unless the operator opts in");
        assertEquals(5, config.memory.retrievalTopK);
        assertEquals(600, config.memory.retrievalMaxChars);
        assertFalse(config.memory.retrievalSettings().enabled(), "off means the ordinary renderer runs");
        assertFalse(config.memory.enabled);
        assertEquals(12, config.memory.maxFactsPerPlayer);
        assertEquals(75, config.memory.compactAtPercent);

        store.save(config);
        assertTrue(
                json(path).getAsJsonObject("extension").get("kept").getAsBoolean(),
                "an unknown field of the old file survives the upgrade");
        assertEquals(
                "off", json(path).getAsJsonObject("memory").get("retrieval").getAsString());
    }

    @Test
    void schema26GainsTheGuideAndAutomaticPlacesOnByDefaultAndKeepsEveryOtherChoice() throws IOException {
        Path path = dir.resolve("server-26-coach.json");
        Files.writeString(path, """
                {"version":26,"chat":{"ambientSpeech":false},"agent":{"goalTickSec":120},
                 "places":{"maxPlaces":64},"custom":{"x":1}}
                """);
        var store = ConfigStores.server(path);
        ServerConfig config = store.load();

        assertEquals(ServerConfig.VERSION, config.version);
        assertTrue(config.coach.enabled, "the guide is on unless the owner turns it off");
        assertEquals(150, config.coach.intervalSec);
        assertEquals(24, config.coach.maxPerHour);
        assertEquals(null, config.coach.profile, "the active profile answers by default");
        assertFalse(config.chat.ambientSpeech, "the owner's ambient switch is kept");
        assertEquals(120, config.agent.goalTickSec);
        assertTrue(config.places.rememberHome, "home is remembered unless the owner turns it off");
        assertTrue(config.places.rememberVillages, "villages are remembered unless the owner turns it off");
        assertEquals(80, config.places.villageRadius);
        assertEquals(64, config.places.maxPlaces, "the owner's place limit is kept");

        store.save(config);
        assertEquals(1, json(path).getAsJsonObject("custom").get("x").getAsInt(), "an unknown field survives");
        assertTrue(json(path).getAsJsonObject("coach").get("enabled").getAsBoolean());
        assertTrue(json(path).getAsJsonObject("places").get("rememberHome").getAsBoolean());
    }

    /**
     * An owner who turned automatic places off on schema 26 was promised "only places you add yourself"; after the
     * upgrade the old switch still keeps the new automatic home and villages off, while their own switches keep their
     * defaults.
     */
    @Test
    void schema26AutomaticPlacesOffAlsoKeepsHomeAndVillagesOff() throws IOException {
        Path path = dir.resolve("server-26-places-off.json");
        Files.writeString(path, "{\"version\":26,\"places\":{\"autoRemember\":false}}");
        ServerConfig config = ConfigStores.server(path).load();

        assertEquals(ServerConfig.VERSION, config.version);
        assertFalse(config.places.autoRemember, "the owner's switch survives the upgrade");
        assertFalse(config.places.landmarks().home(), "no automatic home");
        assertFalse(config.places.landmarks().villages(), "no automatic villages");
        assertFalse(json(path).getAsJsonObject("places").get("autoRemember").getAsBoolean());
    }

    /** A guide profile written into a schema-26 file before that profile exists is kept, and takes over once added. */
    @Test
    void schema26KeepsAGuideProfileThatIsNotConfiguredYet() throws IOException {
        Path path = dir.resolve("server-26-coach-profile.json");
        Files.writeString(path, """
                {"version":26,"activeProfile":"main","profiles":{"main":{}},"coach":{"profile":"cheap"}}
                """);
        var store = ConfigStores.server(path);
        ServerConfig config = store.load();

        assertEquals("cheap", config.coach.profile);
        assertEquals("cheap", json(path).getAsJsonObject("coach").get("profile").getAsString(), "not saved as null");
        assertEquals("main", config.coachProfileName(), "the work profile answers while it is missing");
        config.profiles.put("cheap", new ServerConfig.ProfileConfig());
        assertEquals("cheap", config.coachProfileName(), "the named profile answers once it exists");
    }

    /** Export then import keeps the guide's switch and profile, as the settings screen's transfer does. */
    @Test
    void anImportedSettingsFileCarriesTheGuide() {
        ServerConfig exported = ServerConfig.defaults();
        exported.profiles.put("cheap", new ServerConfig.ProfileConfig());
        exported.coach.enabled = false;
        exported.coach.profile = "cheap";
        com.google.gson.Gson gson = new com.google.gson.Gson();
        ServerConfig imported = gson.fromJson(gson.toJsonTree(exported), ServerConfig.class);

        ServerConfig draft = ServerConfig.defaults();
        draft.adoptImported(imported);

        assertFalse(draft.coach.enabled, "the guide stays off after the import");
        assertEquals("cheap", draft.coachProfileName(), "the guide keeps its profile");
    }

    /** Renaming the guide's profile follows it, so switching the work profile back leaves the guide where it was. */
    @Test
    void renamingAProfileKeepsEveryReferenceToIt() {
        ServerConfig config = ServerConfig.defaults();
        config.profiles.put("cheap", new ServerConfig.ProfileConfig());
        config.activeProfile = "cheap";
        config.coach.profile = "cheap";
        config.agent.dialogue = "cheap";
        config.agent.events = "cheap";
        config.agent.planner = "cheap";

        config.renameProfile("cheap", "budget");
        config.activeProfile = "main";

        assertEquals(List.of("main", "budget"), List.copyOf(config.profiles.keySet()), "the slot is kept");
        assertEquals("budget", config.coachProfileName(), "the guide still answers through the renamed profile");
        assertEquals("budget", config.agent.dialogue);
        assertEquals("budget", config.agent.events);
        assertEquals("budget", config.agent.planner);
    }

    @Test
    void schema22GainsThePlannerModeAndKeepsAnOwnersTimeoutAndUnknownFields() throws IOException {
        Path path = dir.resolve("server-22-planner.json");
        Files.writeString(path, """
                {"version":22,"agent":{"plannerTimeoutSec":45},
                 "custom":{"x":1}}
                """);
        var store = ConfigStores.server(path);
        ServerConfig config = store.load();

        assertEquals(ServerConfig.VERSION, config.version);
        assertEquals("auto", config.agent.plannerMode, "the new planner mode is auto unless chosen");
        assertEquals(45, config.agent.plannerTimeoutSec, "a timeout the owner chose is kept");

        store.save(config);
        assertEquals(
                1, json(path).getAsJsonObject("custom").get("x").getAsInt(), "an unknown field survives the upgrade");
        assertEquals(
                "auto", json(path).getAsJsonObject("agent").get("plannerMode").getAsString());
    }

    @Test
    void schema22MovesTheOldPlannerTimeoutDefaultToForty() throws IOException {
        Path path = dir.resolve("server-22-old-timeout.json");
        Files.writeString(path, "{\"version\":22,\"agent\":{\"plannerTimeoutSec\":60}}");
        assertEquals(40, ConfigStores.server(path).load().agent.plannerTimeoutSec);
    }

    @Test
    void aFreshFileTakesThePlannerDefaults() {
        ServerConfig config = ConfigStores.server(dir.resolve("absent.json")).load();
        assertEquals("auto", config.agent.plannerMode);
        assertEquals(40, config.agent.plannerTimeoutSec);
    }

    @Test
    void anExplicitRetrievalChoiceSurvivesAndOnlyLexicalTurnsItOn() throws IOException {
        Path path = dir.resolve("server-retrieval.json");
        Files.writeString(path, """
                {"version":22,"memory":{"enabled":true,"retrieval":"lexical","retrievalTopK":8,
                 "retrievalMaxChars":900}}
                """);
        ServerConfig config = ConfigStores.server(path).load();
        assertEquals("lexical", config.memory.retrieval);
        assertEquals(8, config.memory.retrievalTopK);
        assertEquals(900, config.memory.retrievalMaxChars);
        var settings = config.memory.retrievalSettings();
        assertTrue(settings.enabled());
        assertEquals(8, settings.topK());
        assertEquals(900, settings.maxChars());
        assertEquals(config.memory.limits(), settings.limits());

        Files.writeString(path, "{\"version\":22,\"memory\":{\"enabled\":false,\"retrieval\":\"lexical\"}}");
        assertFalse(
                ConfigStores.server(path).load().memory.retrievalSettings().enabled(),
                "memory.enabled off still turns retrieval off");
    }

    @Test
    void retrievalSettingsAreNormalizedAndClamped() {
        ServerConfig config = ServerConfig.defaults();
        config.memory.retrieval = " Semantic ";
        config.memory.retrievalTopK = 99;
        config.memory.retrievalMaxChars = 10;
        List<String> problems = config.validate();

        assertEquals("off", config.memory.retrieval, "a semantic backend is not shipped, so it reads as off");
        assertEquals(8, config.memory.retrievalTopK);
        assertEquals(200, config.memory.retrievalMaxChars);
        assertTrue(problems.stream().anyMatch(problem -> problem.contains("memory.retrieval")), problems.toString());
        assertTrue(problems.stream().anyMatch(problem -> problem.contains("memory.retrievalTopK")));
        assertTrue(problems.stream().anyMatch(problem -> problem.contains("memory.retrievalMaxChars")));

        ServerConfig upper = ServerConfig.defaults();
        upper.memory.retrieval = "LEXICAL";
        upper.memory.retrievalTopK = 0;
        upper.memory.retrievalMaxChars = 99_999;
        upper.validate();
        assertEquals("lexical", upper.memory.retrieval, "the value is stored lowercased");
        assertEquals(1, upper.memory.retrievalTopK);
        assertEquals(4_000, upper.memory.retrievalMaxChars);
    }

    @Test
    void transcriptAndCompactionSettingsAreClamped() {
        ServerConfig config = ServerConfig.defaults();
        config.memory.transcriptMaxEntries = 1;
        config.memory.transcriptMaxTextChars = 99_999;
        config.memory.transcriptRetentionDays = 0;
        config.memory.compactAtPercent = 10;
        config.validate();
        assertEquals(20, config.memory.transcriptMaxEntries);
        assertEquals(2_000, config.memory.transcriptMaxTextChars);
        assertEquals(1, config.memory.transcriptRetentionDays);
        assertEquals(50, config.memory.compactAtPercent);
    }

    @Test
    void eachSupportedServerVersionPreservesProfilesAndExplicitChoices() throws IOException {
        for (int version = 3; version < 19; version++) {
            Path path = dir.resolve("server-" + version + ".json");
            String original = """
                    {"version":%d,"activeProfile":"custom","profiles":{"custom":{
                    "provider":"openai","model":"owner-model","apiKey":"test-secret",
                    "baseUrl":"https://example.test/v1","maxTokens":2048,"temperature":0.2,"extension":9}},
                    "companion":{"name":"Buddy"},"chat":{"listenAll":true},
                    "agent":{"maxReplans":0},"tasks":{"defaultFollow":false,
                    "resources":{"allowExpeditions":false,"observationRadius":24}},"extension":{"enabled":true}}
                    """.formatted(version);
            Files.writeString(path, original);
            var store = ConfigStores.server(path);
            ServerConfig config = store.load();
            assertEquals(ServerConfig.VERSION, config.version);
            assertEquals("custom", config.activeProfile);
            assertEquals("owner-model", config.profiles.get("custom").model);
            assertEquals("openai", config.profiles.get("custom").provider);
            assertEquals("test-secret", config.profiles.get("custom").apiKey);
            assertEquals("https://example.test/v1", config.profiles.get("custom").baseUrl);
            assertEquals(2048, config.profiles.get("custom").maxTokens);
            assertEquals(0.2, config.profiles.get("custom").temperature);
            assertEquals("Buddy", config.companion.name);
            assertTrue(config.chat.listenAll);
            assertFalse(config.tasks.defaultFollow);
            assertFalse(config.tasks.resources.allowExpeditions);
            assertEquals(24, config.tasks.resources.observationRadius);
            assertEquals(0, config.agent.maxReplans);
            assertEquals(2, config.agent.plannerRetries);
            assertEquals(120, config.tasks.freeTimeWatchdogSec);
            assertEquals(4, config.tasks.placeIntervalTicks);
            assertTrue(config.mining.protectDrops);
            assertEquals(9, config.mining.catchBlocks);
            assertEquals(200, config.memory.transcriptMaxEntries);
            assertEquals(90, config.memory.compactAtPercent);
            assertTrue(config.memory.compactionEnabled);
            assertFalse(store.hasUnsupportedVersion());
            assertFalse(store.hasProtectedRecovery());
            store.save(config);
            assertEquals(
                    9,
                    json(path)
                            .getAsJsonObject("profiles")
                            .getAsJsonObject("custom")
                            .get("extension")
                            .getAsInt());
            assertTrue(json(path).getAsJsonObject("extension").get("enabled").getAsBoolean());
            try (var files = Files.list(dir)) {
                List<Path> backups = files.filter(
                                p -> p.getFileName().toString().startsWith(path.getFileName() + ".v"))
                        .toList();
                assertEquals(1, backups.size());
                assertEquals(original, Files.readString(backups.getFirst()));
            }
        }
    }

    @Test
    void explicitMiningSettingsOfAnOldFileSurviveAndGarbageIsRepaired() throws IOException {
        Path path = dir.resolve("mining.json");
        Files.writeString(path, """
                {"version":17,"mining":{"protectDrops":false,"valuableBlocks":["minecraft:diamond_ore"],
                "catchBlocks":0,"extension":3}}
                """);
        ServerConfig config = ConfigStores.server(path).load();
        assertFalse(config.mining.protectDrops);
        assertEquals(List.of("minecraft:diamond_ore"), config.mining.valuableBlocks);
        assertEquals(0, config.mining.catchBlocks);

        Path garbage = dir.resolve("mining-garbage.json");
        Files.writeString(garbage, "{\"version\":17,\"mining\":{\"valuableBlocks\":null,\"catchBlocks\":99}}");
        ServerConfig repaired = ConfigStores.server(garbage).load();
        assertFalse(repaired.mining.valuableBlocks.isEmpty());
        assertEquals(27, repaired.mining.catchBlocks);
    }

    @Test
    void personaRenameKeepsTheNewFieldWhenBothArePresent() throws IOException {
        for (String fields : List.of(
                "\"persona\":\"Original personality\"", "\"persona\":\"Old text\",\"description\":\"New text\"")) {
            Path path = dir.resolve("persona.json");
            Files.writeString(path, "{\"version\":12,\"companion\":{" + fields + "}}");
            ServerConfig config = ConfigStores.server(path).load();
            assertEquals(
                    fields.contains("description") ? "New text" : "Original personality", config.companion.description);
            assertFalse(json(path).getAsJsonObject("companion").has("persona"));
        }
    }

    @Test
    void explicitNewSettingsInOldFilesAreNeverReset() throws IOException {
        Path path = dir.resolve("server.json");
        Files.writeString(path, """
                {"version":14,"agent":{"plannerRetries":4},"tasks":{"freeTimeWatchdogSec":240}}
                """);
        ServerConfig config = ConfigStores.server(path).load();
        assertEquals(4, config.agent.plannerRetries);
        assertEquals(240, config.tasks.freeTimeWatchdogSec);
    }

    @Test
    void deletingAProfileDoesNotResurrectItWhileUnknownFieldsOfRetainedProfilesSurvive() throws IOException {
        Path path = dir.resolve("profiles.json");
        Files.writeString(path, """
                {"version":14,"activeProfile":"keep","profiles":{
                "keep":{"apiKey":"test-secret","extension":9},"remove":{"apiKey":"old-secret"}}}
                """);
        var store = ConfigStores.server(path);
        var config = store.load();
        config.profiles.remove("remove");
        store.save(config);
        JsonObject profiles = json(path).getAsJsonObject("profiles");
        assertFalse(profiles.has("remove"));
        assertEquals(9, profiles.getAsJsonObject("keep").get("extension").getAsInt());
        assertFalse(store.load().profiles.containsKey("remove"));
    }

    @Test
    void clientV1PreservesRecognitionPreferencesAndDoesNotEnableSynthesis() throws IOException {
        Path path = dir.resolve("client-v1.json");
        Files.writeString(path, """
                {"version":1,"voice":{"enabled":false,"whisperModel":"small","language":"ru",
                "inputDevice":"Mic","maxRecordSec":45,"extension":7}}
                """);
        var store = ConfigStores.client(path);
        ClientConfig config = store.load();
        assertFalse(config.voice.stt.enabled);
        assertEquals("small", config.voice.stt.local.model);
        assertEquals("ru", config.voice.stt.language);
        assertEquals("Mic", config.voice.stt.inputDevice);
        assertEquals(45, config.voice.stt.maxRecordSec);
        assertFalse(config.voice.tts.enabled);
        assertEquals(ClientConfig.CURRENT_VERSION, config.version);
        assertFalse(json(path).getAsJsonObject("voice").has("whisperModel"));
        store.save(config);
        assertEquals(7, json(path).getAsJsonObject("voice").get("extension").getAsInt());
    }

    @Test
    void clientV5GetsStreamedRepliesByDefaultAndKeepsAnExplicitChoice() throws IOException {
        Path path = dir.resolve("client-v5.json");
        Files.writeString(path, """
                {"version":5,"voice":{"stt":{"enabled":false},"tts":{"enabled":true}}}
                """);
        ClientConfig config = ConfigStores.client(path).load();
        assertTrue(config.voice.streamReplies, "old clients opt in to streamed replies on upgrade");
        assertTrue(config.voice.tts.enabled, "an existing TTS choice survives");
        assertEquals(ClientConfig.CURRENT_VERSION, config.version);

        Files.writeString(path, """
                {"version":6,"voice":{"streamReplies":false}}
                """);
        assertFalse(ConfigStores.client(path).load().voice.streamReplies, "an explicit opt-out stays off");
    }

    @Test
    void clientV4GetsTheSocialDefaultsWithoutLosingVoiceSettings() throws IOException {
        Path path = dir.resolve("client-v4.json");
        Files.writeString(path, """
                {"version":4,"voice":{"stt":{"enabled":true,"provider":"groq"},
                "tts":{"enabled":true,"provider":"local"}}}
                """);
        ClientConfig config = ConfigStores.client(path).load();
        assertEquals(ClientConfig.CURRENT_VERSION, config.version);
        assertTrue(config.voice.stt.enabled);
        assertEquals("groq", config.voice.stt.provider);
        assertTrue(config.voice.tts.enabled);
        assertTrue(config.social.moodMark, "the mood mark is on until the player turns it off");
        ConfigStores.client(path).save(config);
        assertFalse(json(path).getAsJsonObject("social").has("outline"), "the client-wide outline key is gone");
    }

    @Test
    void clientV6TurnsTheCompanionOutlineOffAndKeepsTheMoodMark() throws IOException {
        Path path = dir.resolve("client-v6.json");
        Files.writeString(path, """
                {"version":6,"social":{"outline":true,"moodMark":true}}
                """);
        ClientConfig config = ConfigStores.client(path).load();
        assertEquals(ClientConfig.CURRENT_VERSION, config.version);
        assertTrue(config.social.moodMark, "the mood mark keeps its own switch");
        assertFalse(json(path).getAsJsonObject("social").has("outline"));
    }

    @Test
    void clientV9DropsTheClientWideOutlineKeyBecauseTheSwitchNowBelongsToTheWorld() throws IOException {
        Path path = dir.resolve("client-v9.json");
        Files.writeString(path, """
                {"version":9,"social":{"outline":true,"moodMark":false}}
                """);
        ClientConfig config = ConfigStores.client(path).load();
        assertEquals(ClientConfig.CURRENT_VERSION, config.version);
        assertFalse(config.social.moodMark, "the mood mark keeps its own switch");
        ConfigStores.client(path).save(config);
        assertFalse(json(path).getAsJsonObject("social").has("outline"));
        assertFalse(json(path).getAsJsonObject("social").get("moodMark").getAsBoolean());
    }

    @Test
    void clientV13KeepsSpatialOptOutAndGetsTtsTimingDefaults() throws IOException {
        Path path = dir.resolve("client-v13.json");
        Files.writeString(path, """
                {"version":13,"voice":{"tts":{"spatial":false,"volume":0.4}}}
                """);
        ClientConfig config = ConfigStores.client(path).load();
        var tts = config.voice.tts;
        assertEquals(ClientConfig.CURRENT_VERSION, config.version);
        assertFalse(tts.spatial);
        assertEquals(0.4, tts.volume);
        assertEquals(64, tts.spatialRange);
        assertEquals(0.35, tts.spatialMinVolume);
        assertEquals(1500, tts.captionLingerMillis);
        assertEquals(250, tts.captionFadeMillis);
    }

    @Test
    void clientV14KeepsItsSubtitleSettingsAndGetsTheNameTagAndColourDefaults() throws IOException {
        Path path = dir.resolve("client-v14.json");
        Files.writeString(path, """
                {"version":14,"voice":{"tts":{"captions":false,"captionLingerMillis":900}}}
                """);
        ClientConfig config = ConfigStores.client(path).load();
        var tts = config.voice.tts;
        var defaults = ClientConfig.defaults().voice.tts;
        assertEquals(ClientConfig.CURRENT_VERSION, config.version);
        assertFalse(tts.captions);
        assertEquals(900, tts.captionLingerMillis);
        assertTrue(tts.captionSpeakerLabel);
        assertEquals(defaults.captionSpeakerColor, tts.captionSpeakerColor);
        assertEquals(defaults.captionCompanionColor, tts.captionCompanionColor);
        assertEquals(defaults.captionPlayerColor, tts.captionPlayerColor);
        var saved = json(path).getAsJsonObject("voice").getAsJsonObject("tts");
        assertEquals(
                defaults.captionSpeakerColor, saved.get("captionSpeakerColor").getAsString());
        assertTrue(saved.get("captionSpeakerLabel").getAsBoolean());
    }

    @Test
    void clientV10GetsTheAutoPlaybackAndKeepsItsSpeechSettingsAndUnknownFields() throws IOException {
        Path path = dir.resolve("client-v10.json");
        Files.writeString(path, """
                {"version":10,"voice":{"streamReplies":false,"tts":{"enabled":true,"provider":"elevenlabs",
                "volume":0.4,"spatial":false,"outputDevice":"Speakers","extension":7}}}
                """);
        var store = ConfigStores.client(path);
        ClientConfig config = store.load();
        assertEquals(ClientConfig.CURRENT_VERSION, config.version);
        // Auto uses voice chat only while it is installed and connected; without it nothing changes for the player.
        assertEquals("auto", config.voice.tts.playback);
        assertTrue(config.voice.tts.enabled);
        assertEquals("elevenlabs", config.voice.tts.provider);
        assertEquals(0.4, config.voice.tts.volume);
        assertFalse(config.voice.tts.spatial);
        assertEquals("Speakers", config.voice.tts.outputDevice);
        assertFalse(config.voice.streamReplies);
        store.save(config);
        JsonObject tts = json(path).getAsJsonObject("voice").getAsJsonObject("tts");
        assertEquals("auto", tts.get("playback").getAsString());
        assertEquals(7, tts.get("extension").getAsInt());
    }

    @Test
    void anExplicitBuiltInPlaybackSurvivesAReloadAndOtherValuesBecomeAuto() throws IOException {
        Path path = dir.resolve("client-playback.json");
        Files.writeString(path, """
                {"version":11,"voice":{"tts":{"playback":"builtin"}}}
                """);
        var store = ConfigStores.client(path);
        ClientConfig config = store.load();
        assertEquals("builtin", config.voice.tts.playback);
        store.save(config);
        assertEquals("builtin", store.load().voice.tts.playback);

        Files.writeString(path, """
                {"version":11,"voice":{"tts":{"playback":"voicechat"}}}
                """);
        assertEquals("auto", ConfigStores.client(path).load().voice.tts.playback, "the earlier spelling of auto");
        Files.writeString(path, """
                {"version":11,"voice":{"tts":{"playback":"plasmo"}}}
                """);
        assertEquals("auto", ConfigStores.client(path).load().voice.tts.playback);
    }

    @Test
    void clientV12EnablesSpeechEmotionsAndKeepsAnExplicitOptOutOnReload() throws IOException {
        Path path = dir.resolve("client-v12.json");
        Files.writeString(path, """
                {"version":12,"voice":{"tts":{"enabled":true,"volume":0.4,"extension":7}}}
                """);
        var store = ConfigStores.client(path);
        ClientConfig config = store.load();
        assertEquals(ClientConfig.CURRENT_VERSION, config.version);
        assertTrue(config.voice.tts.speechEmotions);
        assertTrue(config.voice.tts.enabled);
        assertEquals(0.4, config.voice.tts.volume);
        JsonObject migrated = json(path);
        assertEquals(ClientConfig.CURRENT_VERSION, migrated.get("version").getAsInt());
        JsonObject tts = migrated.getAsJsonObject("voice").getAsJsonObject("tts");
        assertTrue(tts.get("speechEmotions").getAsBoolean());
        assertEquals(7, tts.get("extension").getAsInt());

        config.voice.tts.speechEmotions = false;
        store.save(config);
        assertFalse(ConfigStores.client(path).load().voice.tts.speechEmotions);
    }

    @Test
    void clientV2MovesNestedProviderSettingsWithoutLosingCredentialsOrMute() throws IOException {
        Path path = dir.resolve("client-v2.json");
        Files.writeString(path, """
                {"version":2,"voice":{"whisperModel":"tiny","tts":{"enabled":true,"provider":"openai",
                "volume":0,"speakGuests":true,"outputDevice":"Speakers",
                "local":{"voice":"vits-piper-ru_RU-dmitri-medium","speed":1.2},
                "openai":{"apiKey":"test-secret","model":"custom","voice":"nova",
                "baseUrl":"https://example.test/v1","speed":1.1,"extension":7},
                "elevenlabs":{"apiKey":"second-secret","voice":"other"}}}}
                """);
        ClientConfig config = ConfigStores.client(path).load();
        assertEquals("tiny", config.voice.stt.local.model);
        assertTrue(config.voice.tts.enabled);
        assertEquals("openai", config.voice.tts.provider);
        assertEquals(0, config.voice.tts.volume);
        assertTrue(config.voice.tts.speakGuests);
        assertEquals("Speakers", config.voice.tts.outputDevice);
        assertEquals("ru_RU-dmitri-medium", config.voice.tts.local.voice);
        assertEquals(1.2, config.voice.tts.local.speed);
        assertEquals("test-secret", config.voice.tts.cloud.get("openai").apiKey);
        assertEquals("custom", config.voice.tts.cloud.get("openai").model);
        assertEquals("nova", config.voice.tts.cloud.get("openai").voice);
        assertEquals("https://example.test/v1", config.voice.tts.cloud.get("openai").baseUrl);
        assertEquals(1.1, config.voice.tts.cloud.get("openai").speed);
        assertEquals("second-secret", config.voice.tts.cloud.get("elevenlabs").apiKey);
        JsonObject tts = json(path).getAsJsonObject("voice").getAsJsonObject("tts");
        assertFalse(tts.has("openai"));
        assertEquals(
                7,
                tts.getAsJsonObject("cloud")
                        .getAsJsonObject("openai")
                        .get("extension")
                        .getAsInt());
    }

    @Test
    void clientV2AndV3KeepProviderMapsAndExplicitSpatialPreference() throws IOException {
        for (int version : List.of(2, 3)) {
            Path path = dir.resolve("client-" + version + ".json");
            Files.writeString(path, """
                    {"version":%d,"voice":{"stt":{"provider":"groq","cloud":{"groq":{"apiKey":"groq-secret"}}},
                    "tts":{"provider":"yandex","spatial":false,"cloud":{"yandex":{
                    "apiKey":"yandex-secret","folderId":"folder","voice":"filipp"}}}}}
                    """.formatted(version));
            ClientConfig config = ConfigStores.client(path).load();
            assertEquals("groq", config.voice.stt.provider);
            assertEquals("groq-secret", config.voice.stt.cloud.get("groq").apiKey);
            assertEquals("yandex", config.voice.tts.provider);
            assertFalse(config.voice.tts.spatial);
            assertEquals("yandex-secret", config.voice.tts.cloud.get("yandex").apiKey);
            assertEquals("folder", config.voice.tts.cloud.get("yandex").folderId);
            assertEquals("filipp", config.voice.tts.cloud.get("yandex").voice);
        }
    }

    @Test
    void unrecognizedServerAndClientVersionsAreNotGuessed() throws IOException {
        Path path = dir.resolve("unknown.json");
        for (int version : List.of(1, 2, ServerConfig.VERSION + 1)) {
            String source = "{\"version\":" + version + "}";
            Files.writeString(path, source);
            assertThrows(UnsupportedStoreVersionException.class, ConfigStores.server(path)::load);
            assertEquals(source, Files.readString(path));
        }
        String futureClient = "{\"version\":" + (ClientConfig.CURRENT_VERSION + 1) + "}";
        Files.writeString(path, futureClient);
        assertThrows(UnsupportedStoreVersionException.class, ConfigStores.client(path)::load);
        assertEquals(futureClient, Files.readString(path));
    }
}
