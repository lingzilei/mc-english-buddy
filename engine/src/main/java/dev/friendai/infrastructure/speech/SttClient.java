package dev.friendai.infrastructure.speech;

import dev.friendai.features.speech.PreparedRequest;
import dev.friendai.features.speech.ResolvedStt;
import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.features.speech.stt.DeepgramSttProtocol;
import dev.friendai.features.speech.stt.GoogleSttProtocol;
import dev.friendai.features.speech.stt.OpenAiSttProtocol;
import dev.friendai.features.speech.stt.SttPresets;
import dev.friendai.features.speech.stt.SttProtocol;
import dev.friendai.features.speech.stt.YandexSttProtocol;
import dev.friendai.foundation.concurrent.CancelLink;
import dev.friendai.foundation.diagnostics.LogSink;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Sends a recording to the provider named by the protocol and returns its text. */
public final class SttClient {
    private final VoiceHttp http;
    private final Map<String, SttProtocol> protocols;
    private final LogSink usageLog;

    private SttClient(VoiceHttp http, Map<String, SttProtocol> protocols, LogSink usageLog) {
        this.http = http;
        this.protocols = protocols;
        this.usageLog = usageLog;
    }

    /** The protocol ids must match {@link SttPresets} exactly, or every cloud call would fail. */
    public static SttClient withBuiltins(VoiceHttp http) {
        return withBuiltins(http, null);
    }

    public static SttClient withBuiltins(VoiceHttp http, LogSink usageLog) {
        return new SttClient(
                http,
                Map.of(
                        OpenAiSttProtocol.ID, new OpenAiSttProtocol(),
                        GoogleSttProtocol.ID, new GoogleSttProtocol(),
                        DeepgramSttProtocol.ID, new DeepgramSttProtocol(),
                        YandexSttProtocol.ID, new YandexSttProtocol()),
                usageLog);
    }

    public CompletableFuture<String> transcribe(ResolvedStt settings, byte[] wav16k, byte[] pcm16k) {
        SttProtocol protocol = protocols.get(settings.protocol());
        if (protocol == null) {
            return CompletableFuture.failedFuture(
                    new UserFacingException(UserMessage.of("friendai.voice.error.failed")));
        }
        PreparedRequest request;
        try {
            request = protocol.prepare(settings, wav16k, pcm16k);
        } catch (RuntimeException e) {
            // A malformed base URL throws here; the player sees one recognition failure.
            return CompletableFuture.failedFuture(
                    e instanceof UserFacingException userFacing
                            ? userFacing
                            : new UserFacingException(UserMessage.of("friendai.voice.error.failed")));
        }
        var response = http.postJson(request);
        var transcript = response.thenApply(json -> {
            if (protocol instanceof OpenAiSttProtocol) {
                OpenAiSpeechUsage.transcription(
                        usageLog, settings.providerId(), settings.model(), request.body().length, json);
            }
            return protocol.parse(json);
        });
        CancelLink.link(transcript, response);
        if (!OpenAiSttProtocol.usesTranscriptionHints(settings)) return transcript;
        var withRetryHint = transcript.exceptionallyCompose(error -> CompletableFuture.failedFuture(
                VoiceErrors.NETWORK.equals(VoiceErrors.userMessage(error).key()) ? VoiceErrors.tryAgain() : error));
        CancelLink.link(withRetryHint, transcript);
        return withRetryHint;
    }
}
