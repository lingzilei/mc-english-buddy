package dev.friendai.features.speech.tts;

import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.foundation.speech.SpeechUtterance;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Turns text into PCM audio. One engine is built for one resolved configuration and reused for its clips. */
public interface SpeechEngine extends AutoCloseable {
    /** True when this engine can synthesize right now: voice installed or key present, and not closed. */
    boolean isReady();

    /** Runs on the engine's own executor. Failures complete exceptionally with a {@code UserFacingException}. */
    CompletableFuture<TtsClip> synthesize(String text);

    /** Requests a delivery style for this clip when the engine supports it. */
    default CompletableFuture<TtsClip> synthesize(String text, SpeechEmotion emotion) {
        return emotion == null || text == null || text.isEmpty()
                ? synthesize(text)
                : synthesize(new SpeechUtterance(text, List.of(new Cue(0, emotion))));
    }

    /** Requests one clip with the delivery changes inside its text, when the engine supports them. */
    default CompletableFuture<TtsClip> synthesize(SpeechUtterance utterance) {
        return synthesize(utterance.text());
    }

    @Override
    void close();
}
