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
import dev.friendai.foundation.speech.SpeechUtterance;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Turns text into audio through the provider named by the protocol. */
public final class TtsClient {
    private final VoiceHttp http;
    private final Map<String, TtsProtocol> protocols;

    private TtsClient(VoiceHttp http, Map<String, TtsProtocol> protocols) {
        this.http = http;
        this.protocols = protocols;
    }

    public static TtsClient withBuiltins(VoiceHttp http) {
        return new TtsClient(
                http,
                Map.of(
                        OpenAiTtsProtocol.ID, new OpenAiTtsProtocol(),
                        ElevenLabsTtsProtocol.ID, new ElevenLabsTtsProtocol(),
                        GoogleTtsProtocol.ID, new GoogleTtsProtocol(),
                        YandexTtsProtocol.ID, new YandexTtsProtocol()));
    }

    public CompletableFuture<PcmAudio> synthesize(ResolvedTts settings, String text) {
        return synthesize(settings, SpeechUtterance.plain(text));
    }

    public CompletableFuture<PcmAudio> synthesize(ResolvedTts settings, SpeechUtterance utterance) {
        if (TtsPresets.OPENAI_REALTIME.equals(settings.protocol())) {
            return OpenAiRealtimeTtsProtocol.synthesize(http, settings, utterance);
        }
        TtsProtocol protocol = protocols.get(settings.protocol());
        if (protocol == null) {
            return CompletableFuture.failedFuture(
                    new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed")));
        }
        PreparedRequest request;
        try {
            request = protocol.prepare(settings, utterance.text());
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
