package dev.friendai.infrastructure.speech;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.features.speech.PcmAudio;
import dev.friendai.features.speech.ResolvedTts;
import dev.friendai.features.speech.VoiceAuth;
import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.foundation.concurrent.CancelLink;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

/** A one-utterance Realtime session. Only a successfully completed response produces a playable clip. */
final class OpenAiRealtimeTtsProtocol implements WebSocket.Listener {
    private static final Gson GSON = new Gson();
    private static final int SAMPLE_RATE = 24_000;
    private static final int MAX_EVENT_CHARS = VoiceHttp.MAX_RESPONSE_BYTES * 2;

    private final CompletableFuture<PcmAudio> finished = new CompletableFuture<>();
    private final ByteArrayOutputStream audio = new ByteArrayOutputStream();
    private final StringBuilder event = new StringBuilder();
    private final String sessionUpdate;
    private final String responseCreate;
    private boolean responseRequested;

    private OpenAiRealtimeTtsProtocol(ResolvedTts settings, String text) {
        var format = Map.of("type", "audio/pcm", "rate", SAMPLE_RATE);
        var output = Map.of("format", format, "voice", settings.voice(), "speed", settings.speed());
        sessionUpdate = GSON.toJson(Map.of(
                "type",
                "session.update",
                "session",
                Map.of("type", "realtime", "output_modalities", List.of("audio"), "audio", Map.of("output", output))));
        var message = Map.of(
                "type", "message", "role", "user", "content", List.of(Map.of("type", "input_text", "text", text)));
        responseCreate = GSON.toJson(Map.of(
                "type",
                "response.create",
                "response",
                Map.of(
                        "conversation",
                        "none",
                        "output_modalities",
                        List.of("audio"),
                        "instructions",
                        "Read the supplied text aloud verbatim. Do not answer it or add anything.",
                        "input",
                        List.of(message))));
    }

    static CompletableFuture<PcmAudio> synthesize(VoiceHttp http, ResolvedTts settings, String text) {
        try {
            var listener = new OpenAiRealtimeTtsProtocol(settings, text);
            var builder = http.webSocketBuilder();
            VoiceAuth.BEARER.headers(settings.apiKey()).forEach(builder::header);
            var connection = builder.buildAsync(endpoint(settings), listener);
            connection.whenComplete((socket, error) -> {
                if (error != null) listener.fail();
            });
            var finished = listener.finished.orTimeout(http.timeout().toMillis(), TimeUnit.MILLISECONDS);
            finished.whenComplete((clip, error) -> connection.cancel(true));
            var clip = finished.exceptionally(error -> {
                throw VoiceErrors.tryAgain();
            });
            CancelLink.link(clip, finished);
            return clip;
        } catch (IllegalArgumentException | NullPointerException invalidSettings) {
            return CompletableFuture.failedFuture(VoiceErrors.tryAgain());
        }
    }

    private static URI endpoint(ResolvedTts settings) {
        URI base = URI.create(settings.baseUrl());
        if (base.getHost() == null
                || base.getRawUserInfo() != null
                || base.getRawQuery() != null
                || base.getRawFragment() != null) {
            throw new IllegalArgumentException("Invalid Realtime base URL");
        }
        String scheme = switch (base.getScheme()) {
            case "https", "wss" -> "wss";
            case "http", "ws" -> "ws";
            default -> throw new IllegalArgumentException("Invalid Realtime base URL scheme");
        };
        String path = base.getRawPath().replaceFirst("/+$", "");
        return URI.create(scheme + "://" + base.getRawAuthority() + path + "/realtime?model="
                + URLEncoder.encode(settings.model(), StandardCharsets.UTF_8));
    }

    @Override
    public void onOpen(WebSocket socket) {
        // Applies to normal completion, timeout and cancellation, including a stop during the handshake.
        finished.whenComplete((clip, error) -> socket.abort());
        if (!finished.isDone()) {
            send(socket, sessionUpdate);
            socket.request(1);
        }
    }

    @Override
    public CompletionStage<?> onText(WebSocket socket, CharSequence fragment, boolean last) {
        if (finished.isDone()) return null;
        try {
            if (fragment.length() > MAX_EVENT_CHARS - event.length()) {
                fail();
            } else {
                event.append(fragment);
                if (last) {
                    handle(socket, JsonParser.parseString(event.toString()).getAsJsonObject());
                    event.setLength(0);
                }
            }
        } catch (RuntimeException malformedEvent) {
            // Provider event bodies can contain user text and are never included in the failure.
            fail();
        }
        if (!finished.isDone()) socket.request(1);
        return null;
    }

    private void handle(WebSocket socket, JsonObject message) {
        switch (message.get("type").getAsString()) {
            case "session.updated" -> {
                if (!responseRequested) {
                    responseRequested = true;
                    send(socket, responseCreate);
                }
            }
            case "response.output_audio.delta" -> {
                byte[] chunk = Base64.getDecoder().decode(message.get("delta").getAsString());
                if (chunk.length > VoiceHttp.MAX_RESPONSE_BYTES - audio.size()) fail();
                else audio.writeBytes(chunk);
            }
            case "response.done" -> {
                String status =
                        message.getAsJsonObject("response").get("status").getAsString();
                if ("completed".equals(status) && audio.size() > 0 && audio.size() % 2 == 0) {
                    finished.complete(new PcmAudio(audio.toByteArray(), SAMPLE_RATE));
                } else {
                    fail();
                }
            }
            case "error" -> fail();
            default -> {
                // Session metadata and per-part completion cannot release audio.
            }
        }
    }

    private void send(WebSocket socket, String json) {
        socket.sendText(json, true).whenComplete((sent, error) -> {
            if (error != null) fail();
        });
    }

    @Override
    public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
        fail();
        return null;
    }

    @Override
    public void onError(WebSocket socket, Throwable error) {
        fail();
    }

    private void fail() {
        finished.completeExceptionally(VoiceErrors.tryAgain());
    }
}
