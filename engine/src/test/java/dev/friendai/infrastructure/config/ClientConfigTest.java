package dev.friendai.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClientConfigTest {
    @TempDir
    Path dir;

    @Test
    void defaultsMatchSpec() {
        ClientConfig c = ClientConfig.defaults();
        assertTrue(c.voice.stt.enabled);
        assertEquals("local", c.voice.stt.provider);
        assertEquals("base", c.voice.stt.local.model);
        assertEquals("auto", c.voice.stt.language);
        assertNull(c.voice.stt.inputDevice);
        assertEquals(30, c.voice.stt.maxRecordSec);
        assertFalse(c.voice.tts.enabled);
        assertEquals("local", c.voice.tts.provider);
        assertEquals("auto", c.voice.tts.language);
        assertEquals(1.0, c.voice.tts.volume);
        assertEquals(300, c.voice.tts.maxChars);
        assertTrue(c.voice.tts.speechEmotions);
        assertTrue(c.voice.tts.captions);
        assertTrue(c.voice.tts.spatial);
        assertEquals("auto", c.voice.tts.playback);
        assertFalse(c.voice.tts.speakGuests);
        assertNull(c.voice.tts.outputDevice);
        assertNull(c.voice.tts.local.voice);
        assertEquals(1.0, c.voice.tts.local.speed);
    }

    @Test
    void roundTripsThroughStore() {
        ConfigStore<ClientConfig> store = new ConfigStore<>(
                dir.resolve("friendai-client.json"),
                ClientConfig.class,
                ClientConfig::defaults,
                ClientConfig.CURRENT_VERSION);
        ClientConfig c = store.load();
        c.voice.stt.local.model = "small";
        c.voice.stt.inputDevice = "Mic 1";
        c.voice.stt.enabled = false;
        c.voice.tts.volume = 0.5;
        c.voice.tts.captions = false;
        store.save(c);
        ClientConfig again = store.load();
        assertEquals("small", again.voice.stt.local.model);
        assertEquals("Mic 1", again.voice.stt.inputDevice);
        assertFalse(again.voice.stt.enabled);
        assertEquals(0.5, again.voice.tts.volume);
        assertFalse(again.voice.tts.captions);
    }

    @Test
    void validateClampsRecordingLength() {
        ClientConfig c = ClientConfig.defaults();
        c.voice.stt.maxRecordSec = 9999;
        c.validate();
        assertEquals(120, c.voice.stt.maxRecordSec);
    }

    @Test
    void ttsDefaultsAreOffAndLocal() {
        ClientConfig c = ClientConfig.defaults();
        assertFalse(c.voice.tts.enabled);
        assertEquals("local", c.voice.tts.provider);
        assertEquals(1.0, c.voice.tts.volume);
        assertEquals(300, c.voice.tts.maxChars);
        assertEquals(1.0, c.voice.tts.local.speed);
    }

    @Test
    void validateClampsTtsValues() {
        ClientConfig c = ClientConfig.defaults();
        c.voice.tts.volume = 5;
        c.voice.tts.maxChars = 9999;
        c.voice.tts.local.speed = 9;
        c.voice.tts.provider = "bogus";
        c.voice.stt.provider = "bogus";
        c.validate();
        assertEquals(1.0, c.voice.tts.volume);
        assertEquals(500, c.voice.tts.maxChars);
        assertEquals(2.0, c.voice.tts.local.speed);
        assertEquals("local", c.voice.tts.provider);
        assertEquals("local", c.voice.stt.provider);

        c.voice.tts.cloud.get("openai").speed = 9;
        c.voice.tts.cloud.get("elevenlabs").speed = 9;
        c.voice.tts.cloud.get("yandex").speed = 9;
        c.validate();
        assertEquals(2.0, c.voice.tts.cloud.get("openai").speed);
        assertEquals(1.2, c.voice.tts.cloud.get("elevenlabs").speed);
        assertEquals(3.0, c.voice.tts.cloud.get("yandex").speed);
    }

    @Test
    void aJsonWithoutVoiceNumbersGetsTheDocumentedDefaults() throws IOException {
        Path file = dir.resolve("friendai-client.json");
        Files.writeString(file, """
            {"version":%d,"voice":{"stt":{"provider":"local","local":{"model":"base"}},
             "tts":{"provider":"local","local":{}}}}""".formatted(ClientConfig.CURRENT_VERSION));
        ConfigStore<ClientConfig> store =
                new ConfigStore<>(file, ClientConfig.class, ClientConfig::defaults, ClientConfig.CURRENT_VERSION);

        ClientConfig c = store.load();
        c.validate();
        assertEquals(30, c.voice.stt.maxRecordSec);
        assertEquals(1.0, c.voice.tts.volume);
        assertEquals(300, c.voice.tts.maxChars);
    }

    @Test
    void zeroRecordLengthAndMaxCharsFallBackToTheDocumentedDefaults() {
        ClientConfig c = ClientConfig.defaults();
        c.voice.stt.maxRecordSec = 0;
        c.voice.tts.maxChars = 0;
        c.validate();
        assertEquals(30, c.voice.stt.maxRecordSec);
        assertEquals(300, c.voice.tts.maxChars);
    }

    @Test
    void zeroVolumeIsAMuteThatSurvivesSaveAndReload() {
        ConfigStore<ClientConfig> store = new ConfigStore<>(
                dir.resolve("friendai-client.json"),
                ClientConfig.class,
                ClientConfig::defaults,
                ClientConfig.CURRENT_VERSION);
        ClientConfig c = store.load();
        c.voice.tts.volume = 0.0;
        c.validate();
        assertEquals(0.0, c.voice.tts.volume);

        store.save(c);
        ClientConfig again = store.load();
        again.validate();
        assertEquals(0.0, again.voice.tts.volume);
    }

    @Test
    void aZeroSpeedFromGsonMeansNormalSpeed() {
        ClientConfig c = ClientConfig.defaults();
        c.validate();
        c.voice.tts.local.speed = 0;
        c.voice.tts.cloud.get("openai").speed = 0;
        c.validate();
        assertEquals(1.0, c.voice.tts.local.speed);
        assertEquals(1.0, c.voice.tts.cloud.get("openai").speed);
    }

    @Test
    void seedsEachCloudProviderSeparately() {
        ClientConfig c = ClientConfig.defaults();
        c.validate();
        c.voice.tts.cloud.get("openai").apiKey = "sk-openai";
        assertEquals("env:YANDEX_API_KEY", c.voice.tts.cloud.get("yandex").apiKey);
        assertEquals("alena", c.voice.tts.cloud.get("yandex").voice);
        assertEquals("env:GROQ_API_KEY", c.voice.stt.cloud.get("groq").apiKey);
        assertEquals("sk-openai", c.voice.tts.cloud.get("openai").apiKey);
        assertEquals("env:OPENAI_API_KEY", c.voice.stt.cloud.get("openai").apiKey);
    }

    @Test
    void unknownLocalVoiceBecomesTheLanguageDefault() {
        ClientConfig c = ClientConfig.defaults();
        c.voice.tts.local.voice = "not-a-voice";
        c.validate();
        assertNull(c.voice.tts.local.voice);
    }

    @Test
    void anUnknownLocalSttModelIsPreservedNotRewrittenToBase() {
        ClientConfig c = ClientConfig.defaults();
        c.voice.stt.local.model = "parakeet-v3";
        c.validate();
        assertEquals("parakeet-v3", c.voice.stt.local.model);
        ConfigStore<ClientConfig> store = new ConfigStore<>(
                dir.resolve("unknown-model.json"),
                ClientConfig.class,
                ClientConfig::defaults,
                ClientConfig.CURRENT_VERSION);
        store.save(c);
        assertEquals("parakeet-v3", store.load().voice.stt.local.model);
    }

    @Test
    void knownLocalVoiceIsKept() {
        ClientConfig c = ClientConfig.defaults();
        c.voice.tts.local.voice = "en_GB-alba-medium";
        c.validate();
        assertEquals("en_GB-alba-medium", c.voice.tts.local.voice);
    }

    @Test
    void unsupportedOldConfigIsPreservedAndCannotBeSavedOver() throws IOException {
        Path file = dir.resolve("friendai-client.json");
        String original = "{\"version\":3,\"voice\":{\"enabled\":false}}";
        Files.writeString(file, original);
        ConfigStore<ClientConfig> store =
                new ConfigStore<>(file, ClientConfig.class, ClientConfig::defaults, ClientConfig.CURRENT_VERSION);

        assertThrows(UnsupportedStoreVersionException.class, store::load);
        assertThrows(UnsupportedStoreVersionException.class, () -> store.save(ClientConfig.defaults()));
        assertEquals(original, Files.readString(file));
    }

    @Test
    void unsupportedFutureConfigIsPreservedAndCannotBeSavedOver() throws IOException {
        Path file = dir.resolve("friendai-client.json");
        String original = "{\"version\":999,\"voice\":{\"tts\":{\"enabled\":true}}}";
        Files.writeString(file, original);
        ConfigStore<ClientConfig> store =
                new ConfigStore<>(file, ClientConfig.class, ClientConfig::defaults, ClientConfig.CURRENT_VERSION);

        assertThrows(UnsupportedStoreVersionException.class, store::load);
        assertThrows(UnsupportedStoreVersionException.class, () -> store.save(ClientConfig.defaults()));
        assertEquals(original, Files.readString(file));
    }

    @Test
    void spatialDefaultsToOnWhenTheFieldIsAbsent() throws IOException {
        Path file = dir.resolve("friendai-client.json");
        Files.writeString(file, """
            {"version":%d,"voice":{"stt":{"provider":"local"},"tts":{"provider":"local"}}}""".formatted(ClientConfig.CURRENT_VERSION));
        ConfigStore<ClientConfig> store =
                new ConfigStore<>(file, ClientConfig.class, ClientConfig::defaults, ClientConfig.CURRENT_VERSION);
        assertTrue(store.load().voice.tts.spatial);
    }

    @Test
    void captionsDefaultToOnWhenTheFieldIsAbsent() throws IOException {
        Path file = dir.resolve("friendai-client.json");
        Files.writeString(file, """
            {"version":%d,"voice":{"tts":{"enabled":false}}}""".formatted(ClientConfig.CURRENT_VERSION));
        ConfigStore<ClientConfig> store =
                new ConfigStore<>(file, ClientConfig.class, ClientConfig::defaults, ClientConfig.CURRENT_VERSION);
        ClientConfig c = store.load();
        assertFalse(c.voice.tts.enabled);
        assertTrue(c.voice.tts.captions);
    }

    @Test
    void boundsDirectionalVoiceAndCaptionTimingOnLoad() throws IOException {
        Path file = dir.resolve("client.json");
        Files.writeString(file, """
                {"version":%d,"voice":{"tts":{"spatialRange":10000,"spatialMinVolume":-1,
                "captionLingerMillis":-50,"captionFadeMillis":5000}}}
                """.formatted(ClientConfig.CURRENT_VERSION));
        var tts = ConfigStores.client(file).load().voice.tts;
        assertEquals(128, tts.spatialRange);
        assertEquals(0.01, tts.spatialMinVolume);
        assertEquals(0, tts.captionLingerMillis);
        assertEquals(2000, tts.captionFadeMillis);
    }

    @Test
    void captionLabelAndColoursComeFromTheFileWhenTheyAreValid() throws IOException {
        Path file = dir.resolve("client.json");
        Files.writeString(file, """
                {"version":%d,"voice":{"tts":{"captionSpeakerLabel":false,"captionSpeakerColor":"ff8800",
                "captionCompanionColor":" #00ff7f ","captionPlayerColor":"#112233"}}}
                """.formatted(ClientConfig.CURRENT_VERSION));
        var tts = ConfigStores.client(file).load().voice.tts;
        assertFalse(tts.captionSpeakerLabel);
        assertEquals("#FF8800", tts.captionSpeakerColor);
        assertEquals("#00FF7F", tts.captionCompanionColor);
        assertEquals("#112233", tts.captionPlayerColor);
    }

    @Test
    void anInvalidCaptionColourFallsBackToItsOwnDefault() throws IOException {
        Path file = dir.resolve("client.json");
        Files.writeString(file, """
                {"version":%d,"voice":{"tts":{"captionSpeakerColor":"gold","captionCompanionColor":"#FFF",
                "captionPlayerColor":null}}}
                """.formatted(ClientConfig.CURRENT_VERSION));
        var tts = ConfigStores.client(file).load().voice.tts;
        assertEquals(ClientConfig.TtsSection.DEFAULT_CAPTION_SPEAKER_COLOR, tts.captionSpeakerColor);
        assertEquals(ClientConfig.TtsSection.DEFAULT_CAPTION_COMPANION_COLOR, tts.captionCompanionColor);
        assertEquals(ClientConfig.TtsSection.DEFAULT_CAPTION_PLAYER_COLOR, tts.captionPlayerColor);
        assertTrue(tts.captionSpeakerLabel);
    }
}
