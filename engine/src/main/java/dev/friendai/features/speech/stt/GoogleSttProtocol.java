package dev.friendai.features.speech.stt;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.features.speech.PreparedRequest;
import dev.friendai.features.speech.ResolvedStt;
import dev.friendai.features.speech.VoiceAuth;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Google Cloud Speech-to-Text: a JSON body with base64 LINEAR16 audio and an API key header. */
public final class GoogleSttProtocol implements SttProtocol {
    public static final String ID = "google_stt";
    public static final int SAMPLE_RATE = 16000;

    @Override
    public PreparedRequest prepare(ResolvedStt settings, byte[] wav16k, byte[] pcm16k) {
        String language = settings.language() == null || settings.language().isBlank() ? "en-US" : settings.language();
        JsonObject config = new JsonObject();
        config.addProperty("encoding", "LINEAR16");
        config.addProperty("sampleRateHertz", SAMPLE_RATE);
        config.addProperty("languageCode", language);
        config.addProperty("enableAutomaticPunctuation", true);
        JsonObject audio = new JsonObject();
        audio.addProperty("content", Base64.getEncoder().encodeToString(pcm16k));
        JsonObject body = new JsonObject();
        body.add("config", config);
        body.add("audio", audio);
        return new PreparedRequest(
                OpenAiSttProtocol.join(settings.baseUrl(), "/v1/speech:recognize"),
                VoiceAuth.GOOGLE.headers(settings.apiKey()),
                body.toString().getBytes(StandardCharsets.UTF_8),
                "application/json");
    }

    @Override
    public String parse(JsonObject response) {
        if (response == null) {
            throw SttResponse.failed();
        }
        // A successful response with no recognition results can omit the results array.
        JsonElement results = response.get("results");
        if (response.size() == 0
                || (results != null
                        && results.isJsonArray()
                        && results.getAsJsonArray().isEmpty())) {
            throw SttResponse.noWords();
        }
        JsonElement transcript;
        try {
            JsonArray alternatives =
                    results.getAsJsonArray().get(0).getAsJsonObject().getAsJsonArray("alternatives");
            transcript = alternatives.get(0).getAsJsonObject().get("transcript");
        } catch (RuntimeException e) {
            throw SttResponse.failed();
        }
        return SttResponse.transcript(transcript);
    }
}
