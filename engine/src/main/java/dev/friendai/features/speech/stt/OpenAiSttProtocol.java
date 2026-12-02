package dev.friendai.features.speech.stt;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.features.speech.MultipartBody;
import dev.friendai.features.speech.PreparedRequest;
import dev.friendai.features.speech.ResolvedStt;
import dev.friendai.features.speech.VoiceAuth;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** OpenAI's transcription endpoint, also used by any OpenAI-compatible provider such as Groq. */
public final class OpenAiSttProtocol implements SttProtocol {
    public static final String ID = "openai_transcriptions";

    private static final Pattern LANGUAGE_CODE = Pattern.compile("[a-z]{2}");
    private static final Pattern INVALID_KEYWORD = Pattern.compile("[<>\r\n]");

    public static boolean usesTranscriptionHints(ResolvedStt settings) {
        return SttPresets.OPENAI.equals(settings.providerId()) && SttPresets.GPT_TRANSCRIBE.equals(settings.model());
    }

    @Override
    public PreparedRequest prepare(ResolvedStt settings, byte[] wav16k, byte[] pcm16k) {
        MultipartBody body = new MultipartBody(UUID.randomUUID().toString().replace("-", ""))
                .file("file", "audio.wav", "audio/wav", wav16k)
                .field("model", settings.model() == null ? "" : settings.model());
        if (usesTranscriptionHints(settings)) {
            addTranscriptionHints(body, settings);
        } else if (settings.language() != null && !settings.language().isBlank()) {
            body.field("language", settings.language());
        }
        Map<String, String> headers = VoiceAuth.BEARER.headers(settings.apiKey());
        return new PreparedRequest(
                join(settings.baseUrl(), "/audio/transcriptions"), headers, body.build(), body.contentType());
    }

    private static void addTranscriptionHints(MultipartBody body, ResolvedStt settings) {
        String languages = settings.language() == null || settings.language().isBlank() ? "en,zh" : settings.language();
        for (String code : languages.toLowerCase(Locale.ROOT).split(",", -1)) {
            String value = code.strip();
            if (!LANGUAGE_CODE.matcher(value).matches()) {
                throw new UserFacingException(UserMessage.of("friendai.voice.error.unsupported_language"));
            }
            body.field("languages[]", value);
        }
        for (String keyword : settings.keywords().split(",")) {
            String value = keyword.strip();
            if (value.isEmpty()) continue;
            if (INVALID_KEYWORD.matcher(value).find()) throw failed();
            body.field("keywords[]", value);
        }
        if (!settings.prompt().isBlank()) body.field("prompt", settings.prompt());
    }

    @Override
    public String parse(JsonObject response) {
        JsonElement text = response == null ? null : response.get("text");
        if (text == null
                || !text.isJsonPrimitive()
                || !text.getAsJsonPrimitive().isString()
                || text.getAsString().isBlank()) {
            throw failed();
        }
        return text.getAsString().strip();
    }

    static URI join(String baseUrl, String path) {
        String base = baseUrl == null ? "" : baseUrl;
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return URI.create(base + path);
    }

    private static UserFacingException failed() {
        return new UserFacingException(UserMessage.of("friendai.voice.error.failed"));
    }
}
