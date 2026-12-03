package dev.friendai.infrastructure.speech;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.features.speech.PcmAudio;
import dev.friendai.features.speech.ResolvedTts;
import dev.friendai.features.speech.VoiceAuth;
import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.foundation.concurrent.CancelLink;
import dev.friendai.foundation.speech.SpeechUtterance;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.io.ByteArrayOutputStream;
import java.net.ProtocolException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.charset.StandardCharsets;
import java.text.BreakIterator;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** A one-utterance Realtime session. Only a successfully completed response produces a playable clip. */
final class OpenAiRealtimeTtsProtocol implements WebSocket.Listener {
    /**
     * Exact wording in a say tag plus a performance note, following OpenAI's voice and live prompting guides. Checked
     * against the real API on 2026-12-03 with ops/tools/tts-verbatim-smoke.mjs: every word kept, only the delivery
     * changes. The family persona is a lively big-brother teammate for a kid over ten who is new to English.
     */
    static final String INSTRUCTIONS =
            "You are the voice of Max, a lively, cheerful big-brother friend playing Minecraft"
                    + " next to a kid of about ten who is just learning English. Read the text inside <say> tags exactly, word for"
                    + " word: do not add, drop, change or reorder any word, and give no introduction, comment, answer or"
                    + " translation. Do not read punctuation or emoji aloud, and make no sound effects. Change only the"
                    + " delivery: a warm smile in the voice, natural rises and falls, clear and unhurried, like a real friend"
                    + " and not an announcer. Let the feeling follow each sentence: real excitement on wins and good news,"
                    + " gentle worry on warnings, a playful bounce on questions, calm kindness when the kid is stuck. Vary"
                    + " the melody from line to line.";

    private static final Logger LOGGER = LoggerFactory.getLogger(OpenAiRealtimeTtsProtocol.class);
    private static final Gson GSON = new Gson();
    private static final int SAMPLE_RATE = 24_000;
    private static final int MAX_EVENT_CHARS = VoiceHttp.MAX_RESPONSE_BYTES * 2;

    private final CompletableFuture<PcmAudio> finished = new CompletableFuture<>();
    private final ByteArrayOutputStream audio = new ByteArrayOutputStream();
    private final StringBuilder event = new StringBuilder();
    private final String sessionUpdate;
    private final String responseCreate;
    private boolean responseRequested;

    private OpenAiRealtimeTtsProtocol(ResolvedTts settings, SpeechUtterance utterance) {
        var format = Map.of("type", "audio/pcm", "rate", SAMPLE_RATE);
        var output = Map.of("format", format, "voice", settings.voice(), "speed", settings.speed());
        sessionUpdate = GSON.toJson(Map.of(
                "type",
                "session.update",
                "session",
                Map.of("type", "realtime", "output_modalities", List.of("audio"), "audio", Map.of("output", output))));
        var message = Map.of(
                "type",
                "message",
                "role",
                "user",
                "content",
                List.of(Map.of("type", "input_text", "text", "<say>" + utterance.text() + "</say>")));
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
                        instructions(utterance),
                        "input",
                        List.of(message))));
    }

    private static String instructions(SpeechUtterance utterance) {
        var emotions = utterance.emotions();
        if (emotions.isEmpty()) return INSTRUCTIONS;
        String opening = emotions.getFirst().emotion().instructions();
        if (emotions.size() == 1) return INSTRUCTIONS + " " + opening;

        var instructions = new StringBuilder(INSTRUCTIONS)
                .append(" Follow these delivery changes within <say>. Quoted words identify where to switch.")
                .append(" Each delivery applies until the next change.")
                .append(" At the start, use this delivery. ")
                .append(opening);
        var words = BreakIterator.getWordInstance(Locale.ROOT);
        String text = utterance.text();
        for (int i = 1; i < emotions.size(); i++) {
            var cue = emotions.get(i);
            int end = i + 1 < emotions.size() ? emotions.get(i + 1).offset() : text.length();
            String part = text.substring(cue.offset(), end).stripLeading();
            if (part.isEmpty()) continue;
            String anchor = anchor(part, words);
            int anchorOffset = end - part.length();
            instructions.append(" From ");
            int first = text.indexOf(anchor);
            if (first != anchorOffset || text.indexOf(anchor, anchorOffset + 1) >= 0) {
                int occurrence = 1;
                for (int at = first; at < anchorOffset; at = text.indexOf(anchor, at + 1)) occurrence++;
                instructions.append("occurrence ").append(occurrence).append(" of ");
            }
            instructions
                    .append('"')
                    .append(anchor)
                    .append("\" onward, switch delivery. ")
                    .append(cue.emotion().instructions());
        }
        return instructions.toString();
    }

    /** Keep the original substring, including punctuation between words. */
    private static String anchor(String text, BreakIterator words) {
        words.setText(text);
        int count = 0;
        int anchorEnd = 0;
        for (int start = words.first(), end = words.next();
                end != BreakIterator.DONE;
                start = end, end = words.next()) {
            if (!Character.isLetterOrDigit(text.codePointAt(start))) continue;
            anchorEnd = end;
            if (++count == 3) break;
        }
        return text.substring(0, anchorEnd > 0 ? anchorEnd : text.length()).stripTrailing();
    }

    static CompletableFuture<PcmAudio> synthesize(VoiceHttp http, ResolvedTts settings, SpeechUtterance utterance) {
        try {
            var listener = new OpenAiRealtimeTtsProtocol(settings, utterance);
            var builder = http.webSocketBuilder();
            VoiceAuth.BEARER.headers(settings.apiKey()).forEach(builder::header);
            var connection = builder.buildAsync(endpoint(settings), listener);
            connection.whenComplete((socket, error) -> {
                if (error != null) listener.finished.completeExceptionally(error);
            });
            var finished = listener.finished.orTimeout(http.timeout().toMillis(), TimeUnit.MILLISECONDS);
            finished.whenComplete((clip, error) -> connection.cancel(true));
            var clip = finished.exceptionally(error -> {
                throw speechFailure(error);
            });
            CancelLink.link(clip, finished);
            return clip;
        } catch (IllegalArgumentException | NullPointerException invalidSettings) {
            return CompletableFuture.failedFuture(speechFailure(invalidSettings));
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
                finished.completeExceptionally(new ProtocolException());
            } else {
                event.append(fragment);
                if (last) {
                    handle(socket, JsonParser.parseString(event.toString()).getAsJsonObject());
                    event.setLength(0);
                }
            }
        } catch (RuntimeException malformedEvent) {
            // Provider event bodies can contain user text and are never included in the failure.
            finished.completeExceptionally(malformedEvent);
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
                if (chunk.length > VoiceHttp.MAX_RESPONSE_BYTES - audio.size())
                    finished.completeExceptionally(new ProtocolException());
                else audio.writeBytes(chunk);
            }
            case "response.done" -> {
                JsonObject response = message.getAsJsonObject("response");
                String status = response.get("status").getAsString();
                if ("completed".equals(status) && audio.size() > 0 && audio.size() % 2 == 0) {
                    finished.complete(new PcmAudio(audio.toByteArray(), SAMPLE_RATE));
                } else if (response.has("status_details")
                        && response.get("status_details").isJsonObject()) {
                    JsonObject details = response.getAsJsonObject("status_details");
                    providerError(details.has("error") ? details.getAsJsonObject("error") : details);
                } else if ("incomplete".equals(status) || "cancelled".equals(status)) {
                    finished.completeExceptionally(new java.io.EOFException());
                } else {
                    finished.completeExceptionally(new ProtocolException());
                }
            }
            case "error" -> providerError(message.getAsJsonObject("error"));
            default -> {
                // Session metadata and per-part completion cannot release audio.
            }
        }
    }

    private void send(WebSocket socket, String json) {
        socket.sendText(json, true).whenComplete((sent, error) -> {
            if (error != null) finished.completeExceptionally(error);
        });
    }

    @Override
    public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
        finished.completeExceptionally(new SocketClosed(status));
        return null;
    }

    @Override
    public void onError(WebSocket socket, Throwable error) {
        finished.completeExceptionally(error);
    }

    private void providerError(JsonObject error) {
        int status = providerStatus(error, "code");
        if (status == 400) status = providerStatus(error, "type");
        finished.completeExceptionally(new ProviderFailure(status));
    }

    private static int providerStatus(JsonObject error, String field) {
        String value = error != null && error.has(field) && error.get(field).isJsonPrimitive()
                ? error.get(field).getAsString()
                : "";
        return switch (value) {
            case "invalid_api_key", "authentication_error" -> 401;
            case "insufficient_permissions", "permission_denied" -> 403;
            case "rate_limit_exceeded", "rate_limit_error", "insufficient_quota", "billing_hard_limit_reached" -> 429;
            case "server_error" -> 500;
            case "server_is_overloaded", "service_unavailable_error" -> 503;
            default -> 400;
        };
    }

    private static RuntimeException speechFailure(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        if (error instanceof CancellationException stopped) return stopped;
        int status = switch (error) {
            case WebSocketHandshakeException handshake ->
                handshake.getResponse().statusCode();
            case ProviderFailure provider -> provider.status;
            case SocketClosed closed -> closed.status;
            default -> 0;
        };
        LOGGER.warn("Realtime speech failed: {} (status {})", error.getClass().getSimpleName(), status);
        if (status == 401 || status == 403 || status == 429) return VoiceErrors.forStatus(status);
        boolean network = switch (error) {
            case WebSocketHandshakeException ignored -> status == 408 || status >= 500 && status < 600;
            case ProviderFailure ignored -> status >= 500 && status < 600;
            case SocketClosed ignored -> status == 1000 || status == 1001 || status == 1006 || status == 1011;
            case ProtocolException ignored -> false;
            case java.io.IOException ignored -> true;
            case java.util.concurrent.TimeoutException ignored -> true;
            default -> false;
        };
        if (network) return VoiceErrors.tryAgain();
        return new UserFacingException(UserMessage.of("friendai.voice.tts.error.failed"));
    }

    private static final class ProviderFailure extends RuntimeException {
        private final int status;

        private ProviderFailure(int status) {
            this.status = status;
        }
    }

    private static final class SocketClosed extends java.io.EOFException {
        private final int status;

        private SocketClosed(int status) {
            this.status = status;
        }
    }
}
