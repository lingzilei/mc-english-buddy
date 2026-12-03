package dev.friendai.infrastructure.speech;

import dev.friendai.features.speech.PcmAudio;
import dev.friendai.features.speech.PreparedRequest;
import dev.friendai.features.speech.ResolvedTts;
import dev.friendai.features.speech.tts.ElevenLabsTtsProtocol;
import dev.friendai.features.speech.tts.GoogleTtsProtocol;
import dev.friendai.features.speech.tts.OpenAiTtsProtocol;
import dev.friendai.features.speech.tts.TtsPresets;
import dev.friendai.features.speech.tts.TtsProtocol;
import dev.friendai.features.speech.tts.YandexTtsProtocol;
import dev.friendai.foundation.concurrent.CancelLink;
import dev.friendai.foundation.diagnostics.LogSink;
import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Turns text into audio through the provider named by the protocol. */
public final class TtsClient {
    private final VoiceHttp http;
    private final Map<String, TtsProtocol> protocols;
    private final LogSink usageLog;

    private TtsClient(VoiceHttp http, Map<String, TtsProtocol> protocols, LogSink usageLog) {
        this.http = http;
        this.protocols = protocols;
        this.usageLog = usageLog;
    }

    public static TtsClient withBuiltins(VoiceHttp http) {
        return withBuiltins(http, null);
    }

    public static TtsClient withBuiltins(VoiceHttp http, LogSink usageLog) {
        return new TtsClient(
                http,
                Map.of(
                        OpenAiTtsProtocol.ID, new OpenAiTtsProtocol(),
                        ElevenLabsTtsProtocol.ID, new ElevenLabsTtsProtocol(),
                        GoogleTtsProtocol.ID, new GoogleTtsProtocol(),
                        YandexTtsProtocol.ID, new YandexTtsProtocol()),
                usageLog);
    }

    public CompletableFuture<PcmAudio> synthesize(ResolvedTts settings, String text) {
        return synthesize(settings, text, null);
    }

    public CompletableFuture<PcmAudio> synthesize(ResolvedTts settings, String text, SpeechEmotion emotion) {
        if (TtsPresets.OPENAI_REALTIME.equals(settings.protocol())) {
            return OpenAiRealtimeTtsProtocol.synthesize(http, settings, text, emotion, usageLog);
        }
        TtsProtocol protocol = protocols.get(settings.protocol());
        if (protocol == null) {
            return CompletableFuture.failedFuture(
                    new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed")));
        }
        PreparedRequest request;
        try {
            request = protocol.prepare(settings, text);
        } catch (RuntimeException e) {
            // A malformed base URL or voice id throws here; the player sees one synthesis failure.
            return CompletableFuture.failedFuture(
                    e instanceof UserFacingException userFacing
                            ? userFacing
                            : new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed")));
        }
        CompletableFuture<byte[]> wire = http.postBytes(request);
        CompletableFuture<PcmAudio> audio = wire.thenApply(body -> protocol.parse(body, settings));
        CancelLink.link(audio, wire);
        return audio;
    }
}
