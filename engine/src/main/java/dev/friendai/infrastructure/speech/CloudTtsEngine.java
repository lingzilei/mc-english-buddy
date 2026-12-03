package dev.friendai.infrastructure.speech;

import dev.friendai.features.speech.PcmAudio;
import dev.friendai.features.speech.ResolvedTts;
import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.features.speech.tts.SpeechEngine;
import dev.friendai.features.speech.tts.TtsClip;
import dev.friendai.foundation.concurrent.CancelLink;
import dev.friendai.foundation.speech.SpeechUtterance;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.util.concurrent.CompletableFuture;

/** A paid provider reached over HTTP. The key travels in a header and never appears in an error. */
public final class CloudTtsEngine implements SpeechEngine {
    private final ResolvedTts settings;
    private final TtsClient client;
    private volatile boolean closed;

    public CloudTtsEngine(ResolvedTts settings, TtsClient client) {
        this.settings = settings;
        this.client = client;
    }

    @Override
    public boolean isReady() {
        return !closed;
    }

    @Override
    public CompletableFuture<TtsClip> synthesize(String text) {
        return synthesize(SpeechUtterance.plain(text));
    }

    @Override
    public CompletableFuture<TtsClip> synthesize(SpeechUtterance utterance) {
        if (closed) {
            return CompletableFuture.failedFuture(
                    new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed")));
        }
        CompletableFuture<PcmAudio> wire = client.synthesize(settings, utterance);
        CompletableFuture<TtsClip> clip = wire.handle((audio, error) -> {
            if (error != null) {
                throw synthesisFailure(error);
            }
            return new TtsClip(audio.data(), audio.sampleRateHz());
        });
        CancelLink.link(clip, wire);
        return clip;
    }

    /**
     * The shared HTTP layer reports the recognition keys; a failed synthesis must read as a
     * synthesis failure instead. Readiness and protocol errors keep their own message.
     */
    private UserFacingException synthesisFailure(Throwable error) {
        UserMessage message = VoiceErrors.userMessage(error);
        String key = switch (message.key()) {
            case "friendai.voice.error.failed" -> "friendai.voice.tts.error.failed";
            case "friendai.voice.error.auth" -> "friendai.voice.tts.error.auth";
            case "friendai.voice.error.quota" -> "friendai.voice.tts.error.quota";
            case "friendai.voice.error.network" -> "friendai.voice.tts.error.network";
            case VoiceErrors.TRY_AGAIN ->
                "openai_realtime".equals(settings.providerId())
                        ? VoiceErrors.TRY_AGAIN
                        : "friendai.voice.tts.error.failed";
            default -> message.key();
        };
        return new UserFacingException(key.equals(message.key()) ? message : UserMessage.of(key));
    }

    @Override
    public void close() {
        closed = true;
    }
}
