package dev.friendai.features.speech.stt;

import com.google.gson.JsonElement;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;

/** The distinction between an invalid provider reply and a successful recognition with no words. */
final class SttResponse {
    private SttResponse() {}

    static String transcript(JsonElement value) {
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isString()) {
            throw failed();
        }
        String text = value.getAsString().strip();
        if (text.isEmpty()) {
            throw noWords();
        }
        return text;
    }

    static UserFacingException noWords() {
        return new UserFacingException(UserMessage.of("friendai.voice.error.empty"));
    }

    static UserFacingException failed() {
        return new UserFacingException(UserMessage.of("friendai.voice.error.failed"));
    }
}
