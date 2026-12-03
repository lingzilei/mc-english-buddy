package dev.friendai.infrastructure.speech;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.foundation.diagnostics.LogSink;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Maps speech billing metadata to the client's existing structured log without recording audio or text. */
final class OpenAiSpeechUsage {
    private static final Logger LOGGER = LoggerFactory.getLogger(OpenAiSpeechUsage.class);

    private OpenAiSpeechUsage() {}

    static void realtime(LogSink log, String provider, String model, int requestBytes, JsonObject response) {
        JsonObject usage = object(response, "usage");
        if (log == null || usage == null) return;
        JsonObject input = object(usage, "input_token_details");
        JsonObject output = object(usage, "output_token_details");
        JsonObject cached = object(input, "cached_tokens_details");
        var data = base(provider, model, "TTS", requestBytes, usage);
        data.put("inputTextTokens", tokens(input, "text_tokens"));
        data.put("inputAudioTokens", tokens(input, "audio_tokens"));
        data.put("outputTextTokens", tokens(output, "text_tokens"));
        data.put("outputAudioTokens", tokens(output, "audio_tokens"));
        data.put("cacheReadTokens", tokens(input, "cached_tokens"));
        data.put("cacheReadTextTokens", tokens(cached, "text_tokens"));
        data.put("cacheReadAudioTokens", tokens(cached, "audio_tokens"));
        emit(log, data);
    }

    static void transcription(LogSink log, String provider, String model, int requestBytes, JsonObject response) {
        if (log == null) return;
        JsonObject usage = object(response, "usage");
        String duration = seconds(usage, "seconds");
        if (duration == null) duration = seconds(response, "duration");
        if (usage == null && duration == null) return;
        JsonObject input = object(usage, "input_token_details");
        var data = base(provider, model, "STT", requestBytes, usage);
        data.put("inputTextTokens", tokens(input, "text_tokens"));
        data.put("inputAudioTokens", tokens(input, "audio_tokens"));
        data.put("outputTextTokens", null);
        data.put("outputAudioTokens", null);
        data.put("durationSeconds", duration);
        emit(log, data);
    }

    private static Map<String, String> base(
            String provider, String model, String route, int requestBytes, JsonObject usage) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("provider", provider);
        data.put("model", model);
        data.put("route", route);
        data.put("inputTokens", tokens(usage, "input_tokens"));
        data.put("outputTokens", tokens(usage, "output_tokens"));
        data.put("cacheReadTokens", null);
        data.put("cacheWriteTokens", null);
        data.put("reasoningTokens", null);
        data.put("requestBytes", Integer.toString(requestBytes));
        data.put("toolCount", "0");
        return data;
    }

    private static void emit(LogSink log, Map<String, String> data) {
        try {
            log.accept(new LogRecord(
                    0L,
                    System.currentTimeMillis(),
                    LogLevel.INFO,
                    LogCategory.SPEECH,
                    LogKind.RESPONSE,
                    LogEvents.LLM_USAGE,
                    null,
                    null,
                    "",
                    0L,
                    0L,
                    0L,
                    0L,
                    "",
                    0L,
                    -1L,
                    "",
                    data,
                    null));
        } catch (RuntimeException sinkFailure) {
            LOGGER.warn("Failed to record speech usage");
        }
    }

    private static JsonObject object(JsonObject parent, String name) {
        JsonElement value = parent == null ? null : parent.get(name);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    private static String tokens(JsonObject object, String name) {
        JsonElement value = object == null ? null : object.get(name);
        if (!numeric(value)) return null;
        try {
            int tokens = Integer.parseInt(value.getAsString());
            return tokens >= 0 ? Integer.toString(tokens) : null;
        } catch (NumberFormatException invalidCount) {
            return null;
        }
    }

    private static String seconds(JsonObject object, String name) {
        JsonElement value = object == null ? null : object.get(name);
        if (!numeric(value)) return null;
        double seconds = value.getAsDouble();
        return Double.isFinite(seconds) && seconds >= 0 ? Double.toString(seconds) : null;
    }

    private static boolean numeric(JsonElement value) {
        return value != null
                && value.isJsonPrimitive()
                && value.getAsJsonPrimitive().isNumber();
    }
}
