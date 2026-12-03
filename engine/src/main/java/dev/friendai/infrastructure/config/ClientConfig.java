package dev.friendai.infrastructure.config;

import dev.friendai.features.conversation.CompanionPicker;
import dev.friendai.features.speech.VoicePreset;
import dev.friendai.features.speech.stt.SttPresets;
import dev.friendai.features.speech.tts.PlaybackBackends;
import dev.friendai.features.speech.tts.TtsPresets;
import dev.friendai.features.speech.tts.VoiceModels;
import dev.friendai.features.speech.wake.WakeModelCatalog;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogSettings;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalInt;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** friendai-client.json. */
public class ClientConfig {
    public static final int CURRENT_VERSION = 15;

    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/config");
    public int version = CURRENT_VERSION;
    public VoiceSection voice = new VoiceSection();
    public SocialSection social = new SocialSection();
    public LoggingSection logging = new LoggingSection();

    /** How much the client-side log writes; one axis, like the server. */
    public static class LoggingSection {
        public String level = "normal";

        public LogSettings toSettings() {
            return new LogSettings(
                    LogSettings.severity(level),
                    java.util.Set.of(LogCategory.CLIENT, LogCategory.SPEECH),
                    8_388_608L,
                    52_428_800L,
                    7,
                    20,
                    true);
        }
    }

    /** How the owner's companion is shown: the mood mark above the head. */
    public static class SocialSection {
        /** Draw the mood mark above the companion's head. */
        public boolean moodMark = true;
    }

    public static class VoiceSection {
        public SttSection stt = new SttSection();
        public TtsSection tts = new TtsSection();
        /** Hands-free listening; off until the owner asks for it in the settings. */
        public WakeSection wake = new WakeSection();
        /** Ask the server for streamed replies; off buffers the complete response before anything is spoken. */
        public boolean streamReplies = true;
    }

    /**
     * Hands-free wake word. Off by default: the microphone stays closed until the owner enables it, and then it is
     * only open while a session exists, no screen is up and the companion is not speaking.
     */
    public static class WakeSection {
        public boolean enabled = false;
        /** One of the phrases the detector bundle carries; an unknown value falls back to the bundle's first one. */
        public String phrase = WakeModelCatalog.defaultModel().defaultPhrase().text();
        /** Seconds of listening audio kept in the bounded pre-roll, so the first syllable is not clipped. */
        public int preRollSec = 2;
    }

    /** Speech recognition: one local Whisper model or one cloud preset at a time. */
    public static class SttSection {
        public boolean enabled = true;
        public String provider = SttPresets.LOCAL;
        public String language = "auto";
        public String inputDevice = null;
        public int maxRecordSec = 30;
        public String keywords = SttPresets.DEFAULT_KEYWORDS;
        public String prompt = "";
        public LocalStt local = new LocalStt();
        public Map<String, CloudSettings> cloud = new LinkedHashMap<>();
    }

    public static class LocalStt {
        public String model = "base";
    }

    /** Speech synthesis. Disabled by default: nothing is spoken until the player turns it on. */
    public static class TtsSection {
        public static final int MAX_CAPTION_LINGER_MILLIS = 10_000;
        public static final int MAX_CAPTION_FADE_MILLIS = 2_000;
        public static final int DEFAULT_CAPTION_FADE_MILLIS = 250;
        public static final int MIN_SPATIAL_RANGE = 4;
        public static final int MAX_SPATIAL_RANGE = 128;
        public static final double MIN_SPATIAL_VOLUME = 0.01;
        private static final double DEFAULT_SPATIAL_MIN_VOLUME = 0.35;
        /** Minecraft's gold: the name tag in front of the companion's subtitle. */
        public static final String DEFAULT_CAPTION_SPEAKER_COLOR = "#FFAA00";
        /** White, as the companion's subtitle always was. */
        public static final String DEFAULT_CAPTION_COMPANION_COLOR = "#FFFFFF";
        /** Minecraft's gray: dimmer than the companion's white, still about 7:1 against the subtitle panel. */
        public static final String DEFAULT_CAPTION_PLAYER_COLOR = "#AAAAAA";

        private static final Pattern COLOR = Pattern.compile("#?[0-9A-Fa-f]{6}");

        public boolean enabled = false;
        public String provider = TtsPresets.LOCAL;
        public String language = "auto";
        public double volume = 1.0;
        public int maxChars = 300;
        public boolean speakGuests = false;
        public boolean speechEmotions = true;
        /** Subtitles above the hotbar for what the companion says aloud, including Live conversations. */
        public boolean captions = true;
        /** Time a synthesized line remains after playback, including its fade. */
        public int captionLingerMillis = 1_500;
        /** Final fade of synthesized lines and the Live player transcript. */
        public int captionFadeMillis = DEFAULT_CAPTION_FADE_MILLIS;
        /** The companion's name in front of its subtitle, so it reads apart from the player's own line. */
        public boolean captionSpeakerLabel = true;
        /** Subtitle colours as {@code #RRGGBB}: the name tag, the companion's words and the player's Live line. */
        public String captionSpeakerColor = DEFAULT_CAPTION_SPEAKER_COLOR;

        public String captionCompanionColor = DEFAULT_CAPTION_COMPANION_COLOR;
        public String captionPlayerColor = DEFAULT_CAPTION_PLAYER_COLOR;
        /** Replies come from the companion's position; off plays them centred at full volume. */
        public boolean spatial = true;
        /** Direct owner replies sound centred and full volume outside this range. */
        public int spatialRange = CompanionPicker.MAX_NEARBY_RADIUS;
        /** Lowest relative level of a directional direct owner reply. */
        public double spatialMinVolume = DEFAULT_SPATIAL_MIN_VOLUME;
        /**
         * Whether the companion's voice uses the optional Simple Voice Chat mod: {@code auto} (default) speaks and
         * listens through it whenever it is installed and connected, {@code builtin} never does. Whatever voice chat
         * cannot carry falls back to the built-in line and microphone.
         */
        public String playback = PlaybackBackends.AUTO;

        public String outputDevice = null;
        public LocalTts local = new LocalTts();
        public Map<String, CloudSettings> cloud = new LinkedHashMap<>();

        /** The {@code 0xRRGGBB} value of {@code #RRGGBB} (the {@code #} is optional), or empty for anything else. */
        public static OptionalInt parseColor(String text) {
            String hex = text == null ? "" : text.strip();
            if (!COLOR.matcher(hex).matches()) return OptionalInt.empty();
            return OptionalInt.of(Integer.parseInt(hex.replace("#", ""), 16));
        }
    }

    public static class LocalTts {
        /** Null means the language default voice. */
        public String voice = null;

        public double speed = 1.0;
    }

    /** One provider's own settings. Entries are never shared between providers. */
    public static class CloudSettings {
        public String apiKey;
        public String model;
        public String voice;
        public String folderId;
        public String baseUrl;
        public String language;
        public double speed = 1.0;
    }

    public static ClientConfig defaults() {
        return new ClientConfig();
    }

    /** Fills missing or invalid sections and clamps ranges. */
    public void validate() {
        if (logging == null) {
            logging = new LoggingSection();
        }
        String level = logging.level == null ? "" : logging.level.strip().toLowerCase(java.util.Locale.ROOT);
        if (!java.util.List.of("off", "normal", "detailed").contains(level)) {
            level = "normal";
        }
        logging.level = level;
        if (voice == null) {
            voice = new VoiceSection();
        }
        if (voice.stt == null) {
            voice.stt = new SttSection();
        }
        if (voice.tts == null) {
            voice.tts = new TtsSection();
        }
        if (voice.wake == null) {
            voice.wake = new WakeSection();
        }
        validateStt(voice.stt);
        validateTts(voice.tts);
        validateWake(voice.wake);
    }

    private static void validateStt(SttSection stt) {
        if (stt.provider == null || SttPresets.byId(stt.provider).isEmpty()) {
            if (stt.provider != null) {
                LOGGER.warn("Unknown speech recognition provider '{}'; using the local model", stt.provider);
            }
            stt.provider = SttPresets.LOCAL;
        }
        if (stt.local == null) {
            stt.local = new LocalStt();
        }
        if (stt.local.model == null || stt.local.model.isBlank()) {
            stt.local.model = "base";
        }
        if (stt.language == null || stt.language.isBlank()) {
            stt.language = "auto";
        }
        stt.keywords = stt.keywords == null ? SttPresets.DEFAULT_KEYWORDS : stt.keywords.strip();
        stt.prompt = stt.prompt == null ? "" : stt.prompt.strip();
        // A stored or hand-edited 0 means the field was never set, not the clamping minimum.
        stt.maxRecordSec = stt.maxRecordSec <= 0 ? 30 : Math.min(120, stt.maxRecordSec);
        if (stt.cloud == null) {
            stt.cloud = new LinkedHashMap<>();
        }
        for (VoicePreset preset : SttPresets.all()) {
            if (!preset.local()) {
                stt.cloud.computeIfAbsent(preset.id(), id -> cloudDefaults(preset));
            }
        }
        for (Map.Entry<String, CloudSettings> entry : stt.cloud.entrySet()) {
            CloudSettings settings = entry.getValue();
            if (settings == null) {
                settings = new CloudSettings();
                entry.setValue(settings);
            }
            if (settings.speed <= 0) {
                settings.speed = 1.0;
            }
            blankToNull(settings);
        }
    }

    private static void validateWake(WakeSection wake) {
        // Only a phrase the shipped bundle can detect is accepted; anything else silently becomes the default.
        wake.phrase = WakeModelCatalog.defaultModel()
                .phrase(wake.phrase)
                .map(phrase -> phrase.text())
                .orElseGet(() -> WakeModelCatalog.defaultModel().defaultPhrase().text());
        // A stored or hand-edited 0 means the field was never set, not the clamping minimum.
        wake.preRollSec = wake.preRollSec <= 0 ? 2 : Math.min(5, wake.preRollSec);
    }

    private static void validateTts(TtsSection tts) {
        if (tts.provider == null || TtsPresets.byId(tts.provider).isEmpty()) {
            if (tts.provider != null) {
                LOGGER.warn("Unknown speech provider '{}'; using local speech", tts.provider);
            }
            tts.provider = TtsPresets.LOCAL;
        }
        // Volume 0 is a real mute, not an unset field: the slider offers it and a mute is useful.
        tts.volume = clamp(tts.volume, 0.0, 1.0);
        tts.maxChars = tts.maxChars <= 0 ? 300 : Math.max(20, Math.min(500, tts.maxChars));
        tts.captionLingerMillis = Math.clamp(tts.captionLingerMillis, 0, TtsSection.MAX_CAPTION_LINGER_MILLIS);
        tts.captionFadeMillis = Math.clamp(tts.captionFadeMillis, 0, TtsSection.MAX_CAPTION_FADE_MILLIS);
        tts.captionSpeakerColor =
                validColor("captionSpeakerColor", tts.captionSpeakerColor, TtsSection.DEFAULT_CAPTION_SPEAKER_COLOR);
        tts.captionCompanionColor = validColor(
                "captionCompanionColor", tts.captionCompanionColor, TtsSection.DEFAULT_CAPTION_COMPANION_COLOR);
        tts.captionPlayerColor =
                validColor("captionPlayerColor", tts.captionPlayerColor, TtsSection.DEFAULT_CAPTION_PLAYER_COLOR);
        tts.spatialRange = Math.clamp(tts.spatialRange, TtsSection.MIN_SPATIAL_RANGE, TtsSection.MAX_SPATIAL_RANGE);
        tts.spatialMinVolume = Double.isNaN(tts.spatialMinVolume)
                ? TtsSection.DEFAULT_SPATIAL_MIN_VOLUME
                : clamp(tts.spatialMinVolume, TtsSection.MIN_SPATIAL_VOLUME, 1.0);
        if (tts.language == null || tts.language.isBlank()) {
            tts.language = "auto";
        }
        if (tts.playback != null && !PlaybackBackends.known(tts.playback)) {
            LOGGER.warn("Unknown speech playback '{}'; using auto", tts.playback);
        }
        tts.playback = PlaybackBackends.normalize(tts.playback);
        if (tts.local == null) {
            tts.local = new LocalTts();
        }
        if (tts.local.voice != null && VoiceModels.byId(tts.local.voice).isEmpty()) {
            // Validated against the catalog: a stale name falls back to the language default.
            tts.local.voice = null;
        }
        tts.local.speed = clampSpeed(TtsPresets.LOCAL, tts.local.speed <= 0 ? 1.0 : tts.local.speed);
        if (tts.cloud == null) {
            tts.cloud = new LinkedHashMap<>();
        }
        for (VoicePreset preset : TtsPresets.all()) {
            if (!preset.local()) {
                tts.cloud.computeIfAbsent(preset.id(), id -> cloudDefaults(preset));
            }
        }
        for (Map.Entry<String, CloudSettings> entry : tts.cloud.entrySet()) {
            CloudSettings settings = entry.getValue();
            if (settings == null) {
                settings = new CloudSettings();
                entry.setValue(settings);
            }
            // An explicit 0 (hand-edited or written by older code) means the default speed.
            settings.speed = clampSpeed(entry.getKey(), settings.speed <= 0 ? 1.0 : settings.speed);
            blankToNull(settings);
        }
    }

    /** The colour as upper-case {@code #RRGGBB}; anything else is reported and replaced by the default. */
    private static String validColor(String field, String value, String fallback) {
        OptionalInt rgb = TtsSection.parseColor(value);
        if (rgb.isPresent()) return String.format("#%06X", rgb.getAsInt());
        if (value != null) {
            LOGGER.warn("voice.tts.{} '{}' is not a #RRGGBB colour; using {}", field, value, fallback);
        }
        return fallback;
    }

    private static CloudSettings cloudDefaults(VoicePreset preset) {
        CloudSettings settings = new CloudSettings();
        settings.apiKey = preset.defaultApiKey();
        settings.model = preset.defaultModel();
        settings.voice = preset.defaultVoice();
        settings.speed = 1.0;
        return settings;
    }

    private static double clampSpeed(String provider, double speed) {
        return switch (provider) {
            case "elevenlabs" -> clamp(speed, 0.7, 1.2);
            case TtsPresets.OPENAI_REALTIME -> clamp(speed, 0.25, 1.5);
            case "yandex" -> clamp(speed, 0.1, 3.0);
            default -> clamp(speed, 0.5, 2.0);
        };
    }

    private static void blankToNull(CloudSettings settings) {
        settings.apiKey = blankToNull(settings.apiKey);
        settings.model = blankToNull(settings.model);
        settings.voice = blankToNull(settings.voice);
        settings.folderId = blankToNull(settings.folderId);
        String baseUrl = blankToNull(settings.baseUrl);
        settings.baseUrl = baseUrl == null ? null : baseUrl.strip();
        settings.language = blankToNull(settings.language);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
