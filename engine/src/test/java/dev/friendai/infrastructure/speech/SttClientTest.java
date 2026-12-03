package dev.friendai.infrastructure.speech;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.speech.ResolvedStt;
import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.features.speech.stt.OpenAiSttProtocol;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.infrastructure.config.VoiceConfig;
import dev.friendai.testutil.MockHttpServer;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SttClientTest {
    private static final String KEY = "sk-secret-123";

    private MockHttpServer server;
    private SttClient client;

    @BeforeEach
    void setUp() {
        server = new MockHttpServer();
        client = SttClient.withBuiltins(new VoiceHttp(HttpClient.newHttpClient(), Duration.ofSeconds(5)));
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void invalidTranscriptionLanguageDoesNotUploadTheRecording() {
        var section = section("openai");
        section.language = ",";
        var resolved = VoiceConfig.resolveStt(section, "en_us", name -> null);
        var error = assertThrows(
                CompletionException.class,
                () -> client.transcribe(resolved, new byte[] {1}, new byte[] {2})
                        .join());
        assertEquals(
                "friendai.voice.error.unsupported_language",
                VoiceErrors.userMessage(error).key());
        assertEquals(0, server.requests().size());
    }

    @Test
    void explicitLanguageAndCustomVocabularyOverrideTheDefaults() throws Exception {
        server.enqueue(200, "{\"text\":\"采矿\"}");
        var section = section("openai");
        section.language = "zh";
        section.keywords = "钻石, creeper";
        section.prompt = "A child is asking for help in Minecraft.";
        var resolved = VoiceConfig.resolveStt(section, "en_us", name -> null);
        assertEquals(
                "采矿",
                client.transcribe(resolved, new byte[] {1}, new byte[] {2}).get());
        String body = server.requests().getFirst().body();
        assertTrue(body.contains("name=\"languages[]\"\r\n\r\nzh\r\n"));
        assertFalse(body.contains("name=\"languages[]\"\r\n\r\nen\r\n"));
        assertTrue(body.contains("name=\"keywords[]\"\r\n\r\n钻石\r\n"));
        assertFalse(body.contains("name=\"keywords[]\"\r\n\r\nMax\r\n"));
        assertTrue(body.contains("name=\"prompt\"\r\n\r\nA child is asking for help in Minecraft."));
    }

    @Test
    void stalledTranscriptionBodyTimesOutAndDoesNotSubmitAgain() {
        server.enqueueStreamDelayed(200, List.of("{\"text\":", "\"late\"}"), 2_000);
        var timed = SttClient.withBuiltins(new VoiceHttp(HttpClient.newHttpClient(), Duration.ofMillis(500)));
        var error = assertThrows(
                CompletionException.class,
                () -> timed.transcribe(openAi(KEY), new byte[] {1}, new byte[] {2})
                        .join());
        assertEquals(
                "friendai.voice.error.try_again", VoiceErrors.userMessage(error).key());
        assertEquals(1, server.requests().size());
    }

    @Test
    void gptTranscribeSendsBothLanguageHintsAndMinecraftVocabulary() throws Exception {
        server.enqueue(200, "{\"text\":\"Max, make a torch.\",\"languages\":[{\"code\":\"en\"}]}");
        var section = section("openai");
        section.language = "auto";
        var resolved = VoiceConfig.resolveStt(section, "en_us", name -> null);
        assertEquals(
                "Max, make a torch.",
                client.transcribe(resolved, new byte[] {1}, new byte[] {2}).get());
        String body = server.requests().getFirst().body();
        assertTrue(body.contains("name=\"languages[]\"\r\n\r\nen\r\n"), body);
        assertTrue(body.contains("name=\"languages[]\"\r\n\r\nzh\r\n"), body);
        assertTrue(body.contains("name=\"keywords[]\"\r\n\r\nMax\r\n"), body);
        assertTrue(body.contains("name=\"keywords[]\"\r\n\r\ntorch\r\n"), body);
        assertFalse(body.contains("name=\"language\""), body);
    }

    @Test
    void gptTranscribeNetworkFailureAsksForOneRepeat() {
        ResolvedStt resolved = openAi(KEY);
        server.close();
        var error = assertThrows(
                CompletionException.class,
                () -> client.transcribe(resolved, new byte[] {1}, new byte[] {2})
                        .join());
        assertEquals(
                "friendai.voice.error.try_again", VoiceErrors.userMessage(error).key());
        assertEquals(0, server.requests().size());
    }

    @Test
    void transcribesThroughMockServer() throws Exception {
        server.enqueue(200, "{\"text\":\"hello\"}");
        String text =
                client.transcribe(openAi(KEY), new byte[] {1}, new byte[] {2}).get();
        assertEquals("hello", text);
        assertEquals("/v1/audio/transcriptions", server.requests().get(0).path());
        assertEquals("Bearer " + KEY, server.requests().get(0).header("authorization"));
    }

    @Test
    void reportsProviderTokenUsageWithoutTranscribingItIntoTheLog() throws Exception {
        server.enqueue(200, usageFixture("tokens"));
        List<LogRecord> records = new ArrayList<>();
        var text = SttClient.withBuiltins(
                        new VoiceHttp(HttpClient.newHttpClient(), Duration.ofSeconds(5)), records::add)
                .transcribe(openAi(KEY), new byte[] {1}, new byte[] {2})
                .get();
        assertEquals("A fixture transcript.", text);
        assertEquals(1, records.size());
        var record = records.getFirst();
        assertEquals(LogCategory.SPEECH, record.category());
        assertEquals("llm.usage", record.event());
        var data = record.data();
        assertEquals("STT", data.get("route"));
        assertEquals("openai", data.get("provider"));
        assertEquals("gpt-transcribe", data.get("model"));
        assertEquals("14", data.get("inputTokens"));
        assertEquals("45", data.get("outputTokens"));
        assertEquals("0", data.get("inputTextTokens"));
        assertEquals("14", data.get("inputAudioTokens"));
        assertEquals("0", data.get("toolCount"));
        assertEquals(
                Integer.toString(server.requests().getFirst().body().getBytes(StandardCharsets.UTF_8).length),
                data.get("requestBytes"));
        assertTrue(data.containsKey("durationSeconds"));
        assertNull(data.get("durationSeconds"));
        assertFalse(record.toString().contains(text));
        assertFalse(record.toString().contains(KEY));
    }

    @Test
    void reportsTheProviderDurationAndLeavesUnavailableTokenCountsNull() throws Exception {
        server.enqueue(200, usageFixture("duration"));
        List<LogRecord> records = new ArrayList<>();
        SttClient.withBuiltins(new VoiceHttp(HttpClient.newHttpClient(), Duration.ofSeconds(5)), records::add)
                .transcribe(openAi(KEY), new byte[] {1}, new byte[] {2})
                .get();
        assertEquals(1, records.size());
        var data = records.getFirst().data();
        assertEquals("2.75", data.get("durationSeconds"));
        for (String field :
                List.of("inputTokens", "outputTokens", "cacheReadTokens", "cacheWriteTokens", "reasoningTokens")) {
            assertTrue(data.containsKey(field), field);
            assertNull(data.get(field), field);
        }
    }

    private static String usageFixture(String variant) throws Exception {
        // Usage shapes from
        // https://developers.openai.com/api/reference/resources/audio/subresources/transcriptions/methods/create
        try (var input =
                SttClientTest.class.getResourceAsStream("/speech-usage/openai-transcription-" + variant + ".json")) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void openAiAnswerWithoutATranscriptFieldIsOnePlayerFacingFailure() {
        server.enqueue(200, "{}");
        CompletionException e = assertThrows(
                CompletionException.class,
                () -> client.transcribe(openAi(KEY), new byte[0], new byte[0]).join());
        UserFacingException cause = assertInstanceOf(UserFacingException.class, e.getCause());
        assertEquals("friendai.voice.error.failed", cause.userMessage().key());
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "openai | {\"text\":\"\"}",
                "openai | {\"text\":\"  \"}",
                "groq | {\"text\":\"\"}",
                "yandex | {\"result\":\"\"}",
                "deepgram | {\"results\":{\"channels\":[{\"alternatives\":[{\"transcript\":\"\"}]}]}}",
                "google | {\"results\":[{\"alternatives\":[{\"transcript\":\"\"}]}]}",
                "google | {\"results\":[]}",
                "google | {}",
            })
    void successfulRecognitionWithoutWordsAsksThePlayerToRepeat(String provider, String body) {
        server.enqueue(200, body);
        ResolvedStt settings = VoiceConfig.resolveStt(section(provider), "en_us", name -> null);
        CompletionException error = assertThrows(
                CompletionException.class,
                () -> client.transcribe(settings, new byte[] {1}, new byte[] {2})
                        .join());

        assertEquals(
                "friendai.voice.error.empty", VoiceErrors.userMessage(error).key());
        assertEquals(1, server.requests().size());
    }

    @Test
    void serviceUnavailableKeepsTheServiceErrorEvenWithBlankText() {
        server.enqueue(503, "{\"text\":\"\"}");
        CompletionException error = assertThrows(
                CompletionException.class,
                () -> client.transcribe(openAi(KEY), new byte[] {1}, new byte[] {2})
                        .join());

        assertEquals(
                "friendai.voice.error.try_again", VoiceErrors.userMessage(error).key());
        assertEquals(1, server.requests().size());
    }

    @Test
    void nonJsonAnswerIsOnePlayerFacingFailure() {
        server.enqueue(200, "<html>not audio</html>");
        CompletionException e = assertThrows(
                CompletionException.class,
                () -> client.transcribe(openAi(KEY), new byte[0], new byte[0]).join());
        UserFacingException cause = assertInstanceOf(UserFacingException.class, e.getCause());
        assertEquals("friendai.voice.error.failed", cause.userMessage().key());
    }

    @Test
    void rejectedKeyIsAnAuthFailureWithoutLeakingTheKey() {
        server.enqueue(401, "{\"error\":\"bad key\"}");
        CompletionException e = assertThrows(
                CompletionException.class,
                () -> client.transcribe(openAi(KEY), new byte[0], new byte[0]).join());
        UserFacingException cause = assertInstanceOf(UserFacingException.class, e.getCause());
        assertEquals("friendai.voice.error.auth", cause.userMessage().key());
        assertFalse(cause.getMessage().contains(KEY));
        assertFalse(client.toString().contains(KEY));
        assertFalse(server.requests().get(0).path().contains(KEY));
        assertFalse(server.requests().get(0).body().contains(KEY));
    }

    @Test
    void unknownProtocolFailsWithoutTouchingTheNetwork() {
        ResolvedStt unknown = new ResolvedStt("openai", "not_a_protocol", server.baseUrl(), "k", "m", "", null);
        CompletionException e = assertThrows(
                CompletionException.class,
                () -> client.transcribe(unknown, new byte[0], new byte[0]).join());
        UserFacingException cause = assertInstanceOf(UserFacingException.class, e.getCause());
        assertEquals("friendai.voice.error.failed", cause.userMessage().key());
        assertEquals(0, server.requests().size());
    }

    @Test
    void aMalformedBaseUrlBecomesOnePlayerFacingFailure() {
        ResolvedStt malformed = new ResolvedStt(
                "openai", OpenAiSttProtocol.ID, "::not a valid base url", KEY, "gpt-transcribe", "ru", null);
        CompletionException e = assertThrows(
                CompletionException.class,
                () -> client.transcribe(malformed, new byte[0], new byte[0]).join());
        UserFacingException cause = assertInstanceOf(UserFacingException.class, e.getCause());
        assertEquals("friendai.voice.error.failed", cause.userMessage().key());
        assertFalse(cause.getMessage().contains("::not a valid base url"));
    }

    @Test
    void everyPresetHasAProtocolRegisteredInTheClient() throws Exception {
        for (String provider : List.of("openai", "groq", "yandex")) {
            server.enqueue(200, provider.equals("yandex") ? "{\"result\":\"hi\"}" : "{\"text\":\"hi\"}");
            ResolvedStt settings = VoiceConfig.resolveStt(section(provider), "en_us", name -> null);
            assertEquals(
                    "hi",
                    client.transcribe(settings, new byte[0], new byte[0]).get(),
                    "the protocol id of preset " + provider + " is not registered");
        }
    }

    private ClientConfig.SttSection section(String provider) {
        ClientConfig.SttSection section = new ClientConfig.SttSection();
        section.provider = provider;
        section.language = "ru";
        ClientConfig.CloudSettings cloud = new ClientConfig.CloudSettings();
        cloud.apiKey = "k";
        cloud.folderId = "f";
        cloud.baseUrl = server.baseUrl() + "/v1";
        section.cloud.put(provider, cloud);
        return section;
    }

    private ResolvedStt openAi(String key) {
        return new ResolvedStt(
                "openai", OpenAiSttProtocol.ID, server.baseUrl() + "/v1", key, "gpt-transcribe", "ru", null);
    }
}
