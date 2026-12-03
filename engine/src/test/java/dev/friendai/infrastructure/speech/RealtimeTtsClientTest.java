package dev.friendai.infrastructure.speech;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.features.speech.VoiceErrors;
import dev.friendai.features.speech.tts.SpeechEngine;
import dev.friendai.features.speech.tts.TtsClip;
import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.foundation.speech.SpeechUtterance;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.infrastructure.config.VoiceConfig;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class RealtimeTtsClientTest {
    private static final String LINE = "Make a torch, Max.";
    private static final String DONE = """
            {"type":"response.done","response":{"status":"completed"}}
            """;
    private static final String AUDIO_DONE = """
            {"type":"response.output_audio.done"}
            """;

    @Test
    void playsOnePcmClipOnlyAfterTheResponseCompletes() throws Exception {
        try (var server = new LoopbackSocket()) {
            var clip = speak(server, Duration.ofSeconds(5));
            try (var peer = server.acceptSpeech()) {
                peer.send(false, 1, "{\"type\":\"response.output_audio.delta\",");
                peer.send(true, 0, "\"delta\":\"AQI=\"}");
                peer.send(true, 1, "{\"type\":\"response.output_audio.delta\",\"delta\":\"AwQ=\"}");
                peer.send(true, 1, AUDIO_DONE);
                assertThrows(java.util.concurrent.TimeoutException.class, () -> clip.get(150, TimeUnit.MILLISECONDS));
                peer.send(true, 1, DONE);
                TtsClip result = clip.get(5, TimeUnit.SECONDS);
                assertArrayEquals(new byte[] {1, 2, 3, 4}, result.pcm16le());
                assertEquals(24_000, result.sampleRate());
            }
        }
    }

    @Test
    void eachUtteranceSendsItsOwnDeliveryInstruction() throws Exception {
        try (var server = new LoopbackSocket();
                var engine = engine(server.baseUrl(), Duration.ofSeconds(5))) {
            for (var emotion : List.of(SpeechEmotion.URGENT, SpeechEmotion.SAD)) {
                var clip = engine.synthesize(LINE, emotion);
                try (var peer =
                        server.acceptSpeech(OpenAiRealtimeTtsProtocol.INSTRUCTIONS + " " + emotion.instructions())) {
                    peer.send(true, 1, "{\"type\":\"response.output_audio.delta\",\"delta\":\"AQI=\"}");
                    peer.send(true, 1, DONE);
                    assertArrayEquals(
                            new byte[] {1, 2}, clip.get(5, TimeUnit.SECONDS).pcm16le());
                }
            }
            var legacyClip = engine.synthesize(LINE);
            try (var peer = server.acceptSpeech()) {
                peer.send(true, 1, "{\"type\":\"response.output_audio.delta\",\"delta\":\"AQI=\"}");
                peer.send(true, 1, DONE);
                assertArrayEquals(
                        new byte[] {1, 2}, legacyClip.get(5, TimeUnit.SECONDS).pcm16le());
            }
        }
    }

    @Test
    void changesToneTwiceInOneVerbatimRealtimeRequest() throws Exception {
        String line = "Just dirt again, wait, what is that above us, whoa, diamonds!";
        var utterance = new SpeechUtterance(
                line,
                List.of(
                        new Cue(0, SpeechEmotion.CALM),
                        new Cue(line.indexOf("wait"), SpeechEmotion.CURIOUS),
                        new Cue(line.indexOf("whoa"), SpeechEmotion.EXCITED)));
        String instructions = OpenAiRealtimeTtsProtocol.INSTRUCTIONS
                + " Follow these delivery changes within <say>. Quoted words identify where to switch."
                + " Each delivery applies until the next change."
                + " At the start, use this delivery. " + SpeechEmotion.CALM.instructions()
                + " From \"wait, what is\" onward, switch delivery. " + SpeechEmotion.CURIOUS.instructions()
                + " From \"whoa, diamonds\" onward, switch delivery. " + SpeechEmotion.EXCITED.instructions();
        try (var server = new LoopbackSocket();
                var engine = engine(server.baseUrl(), Duration.ofSeconds(5))) {
            var clip = engine.synthesize(utterance);
            try (var peer = server.acceptSpeech(instructions, line)) {
                peer.send(true, 1, "{\"type\":\"response.output_audio.delta\",\"delta\":\"AQI=\"}");
                peer.send(true, 1, DONE);
                assertArrayEquals(
                        new byte[] {1, 2}, clip.get(5, TimeUnit.SECONDS).pcm16le());
                assertEquals(-1, peer.input.read(), "the one completed request closes the session");
            }
        }
    }

    @Test
    void identifiesTheSecondOccurrenceWhenAnAnchorRepeats() throws Exception {
        String line = "Wait for me, then wait for me, no, wait for me!";
        var utterance = new SpeechUtterance(
                line, List.of(new Cue(0, SpeechEmotion.CALM), new Cue(line.lastIndexOf("wait"), SpeechEmotion.URGENT)));
        String instructions = OpenAiRealtimeTtsProtocol.INSTRUCTIONS
                + " Follow these delivery changes within <say>. Quoted words identify where to switch."
                + " Each delivery applies until the next change."
                + " At the start, use this delivery. " + SpeechEmotion.CALM.instructions()
                + " From occurrence 2 of \"wait for me\" onward, switch delivery. "
                + SpeechEmotion.URGENT.instructions();
        try (var server = new LoopbackSocket();
                var engine = engine(server.baseUrl(), Duration.ofSeconds(5))) {
            var clip = engine.synthesize(utterance);
            try (var peer = server.acceptSpeech(instructions, line)) {
                peer.send(true, 1, "{\"type\":\"response.output_audio.delta\",\"delta\":\"AQI=\"}");
                peer.send(true, 1, DONE);
                assertArrayEquals(
                        new byte[] {1, 2}, clip.get(5, TimeUnit.SECONDS).pcm16le());
            }
        }
    }

    @Test
    void anIncompleteResponseDiscardsPartialAudioAndAsksForARepeat() throws Exception {
        try (var server = new LoopbackSocket()) {
            var clip = speak(server, Duration.ofSeconds(5));
            try (var peer = server.acceptSpeech()) {
                peer.send(true, 1, "{\"type\":\"response.output_audio.delta\",\"delta\":\"AQI=\"}");
                peer.send(true, 1, AUDIO_DONE);
                peer.send(true, 1, DONE.replace("completed", "incomplete"));
                assertRetryHint(clip);
                assertEquals(-1, peer.input.read(), "the failed session stays closed");
            }
        }
    }

    @Test
    void timeoutAndStopCloseTheSocketWithoutReleasingAudio() throws Exception {
        try (var server = new LoopbackSocket()) {
            var clip = speak(server, Duration.ofSeconds(2));
            try (var peer = server.acceptSpeech()) {
                peer.send(true, 1, "{\"type\":\"response.output_audio.delta\",\"delta\":\"AQI=\"}");
                assertRetryHint(clip);
                assertEquals(-1, peer.input.read(), "the timed-out session stays closed");
            }

            var stopped = speak(server, Duration.ofSeconds(5));
            try (var peer = server.acceptSpeech()) {
                assertTrue(stopped.cancel(true));
                assertEquals(-1, peer.input.read(), "stop closes the active transport");
                assertTrue(stopped.isCancelled());
            }
        }
    }

    private static void assertRetryHint(CompletableFuture<TtsClip> clip) {
        var error = assertThrows(ExecutionException.class, () -> clip.get(5, TimeUnit.SECONDS));
        assertEquals(
                "friendai.voice.error.try_again", VoiceErrors.userMessage(error).key());
    }

    private static CompletableFuture<TtsClip> speak(LoopbackSocket server, Duration timeout) {
        return speak(server.baseUrl(), timeout);
    }

    private static CompletableFuture<TtsClip> speak(String baseUrl, Duration timeout) {
        return engine(baseUrl, timeout).synthesize(LINE);
    }

    private static SpeechEngine engine(String baseUrl, Duration timeout) {
        var section = new ClientConfig.TtsSection();
        section.provider = "openai_realtime";
        var openai = new ClientConfig.CloudSettings();
        openai.baseUrl = baseUrl;
        openai.apiKey = "synthetic";
        section.cloud.put(section.provider, openai);
        var settings = VoiceConfig.resolveTts(section, "en_us", name -> null);
        var tts = TtsClient.withBuiltins(new VoiceHttp(HttpClient.newHttpClient(), timeout));
        return new CloudTtsEngine(settings, tts);
    }

    /** Minimal local test peer for the RFC 6455 handshake and text frames used by this provider. */
    private static final class LoopbackSocket implements AutoCloseable {
        private final ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));

        LoopbackSocket() throws IOException {
            socket.setSoTimeout(5_000);
        }

        String baseUrl() {
            return "http://127.0.0.1:" + socket.getLocalPort() + "/v1/";
        }

        Peer acceptSpeech() throws IOException, NoSuchAlgorithmException {
            return acceptSpeech(OpenAiRealtimeTtsProtocol.INSTRUCTIONS);
        }

        Peer acceptSpeech(String expectedInstructions) throws IOException, NoSuchAlgorithmException {
            return acceptSpeech(expectedInstructions, LINE);
        }

        Peer acceptSpeech(String expectedInstructions, String expectedText)
                throws IOException, NoSuchAlgorithmException {
            Peer peer = new Peer(socket.accept());
            try {
                assertEquals("GET /v1/realtime?model=gpt-realtime-2.1-mini HTTP/1.1", peer.line());
                String key = null;
                boolean auth = false;
                for (String header = peer.line(); !header.isEmpty(); header = peer.line()) {
                    String[] value = header.split(": ", 2);
                    if (value[0].equalsIgnoreCase("Sec-WebSocket-Key")) key = value[1];
                    if (value[0].equalsIgnoreCase("Authorization")) auth = value[1].equals("Bearer synthetic");
                }
                assertTrue(auth);
                String accept = key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
                byte[] hash = MessageDigest.getInstance("SHA-1").digest(accept.getBytes(StandardCharsets.US_ASCII));
                peer.socket
                        .getOutputStream()
                        .write(("HTTP/1.1 101 Switching Protocols\r\n"
                                        + "Connection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Accept: "
                                        + Base64.getEncoder().encodeToString(hash) + "\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
                var update = peer.readEvent();
                assertEquals("session.update", update.get("type").getAsString());
                var output = update.getAsJsonObject("session")
                        .getAsJsonObject("audio")
                        .getAsJsonObject("output");
                assertEquals("cedar", output.get("voice").getAsString());
                assertEquals(
                        24_000, output.getAsJsonObject("format").get("rate").getAsInt());
                peer.send(true, 1, "{\"type\":\"session.updated\"}");
                var create = peer.readEvent();
                assertEquals("response.create", create.get("type").getAsString());
                assertFalse(create.toString().contains("synthetic"));
                var response = create.getAsJsonObject("response");
                assertEquals(
                        "audio",
                        response.getAsJsonArray("output_modalities").get(0).getAsString());
                var item = response.getAsJsonArray("input").get(0).getAsJsonObject();
                assertEquals(expectedInstructions, response.get("instructions").getAsString());
                assertEquals(
                        "<say>" + expectedText + "</say>",
                        item.getAsJsonArray("content")
                                .get(0)
                                .getAsJsonObject()
                                .get("text")
                                .getAsString());
                return peer;
            } catch (IOException | NoSuchAlgorithmException | RuntimeException | AssertionError failure) {
                peer.close();
                throw failure;
            }
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    private static final class Peer implements AutoCloseable {
        private final Socket socket;
        private final DataInputStream input;

        Peer(Socket socket) throws IOException {
            this.socket = socket;
            socket.setSoTimeout(5_000);
            input = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        }

        String line() throws IOException {
            var line = new ByteArrayOutputStream();
            for (int next = input.readUnsignedByte(); next != '\n'; next = input.readUnsignedByte()) line.write(next);
            return line.toString(StandardCharsets.US_ASCII).strip();
        }

        JsonObject readEvent() throws IOException {
            assertEquals(0x81, input.readUnsignedByte());
            int size = input.readUnsignedByte() & 0x7f;
            if (size == 126) size = input.readUnsignedShort();
            byte[] mask = input.readNBytes(4);
            byte[] bytes = input.readNBytes(size);
            for (int i = 0; i < bytes.length; i++) bytes[i] ^= mask[i % 4];
            return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8))
                    .getAsJsonObject();
        }

        void send(boolean last, int opcode, String text) throws IOException {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            assertTrue(bytes.length < 126, "the test peer sends short frames");
            var output = socket.getOutputStream();
            output.write((last ? 0x80 : 0) | opcode);
            output.write(bytes.length);
            output.write(bytes);
            output.flush();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    @Test
    void sendsTheCloudAuthAndQuotaMessagesOnFailedHandshakes() throws Exception {
        try (var server = new dev.friendai.testutil.MockHttpServer()) {
            for (int status : List.of(401, 403, 429, 503, 400)) {
                server.enqueue(status, "{\"private\":\"must never appear\"}");
                var clip = speak(server.baseUri().resolve("/v1/").toString(), Duration.ofSeconds(5));
                var error = assertThrows(ExecutionException.class, () -> clip.get(5, TimeUnit.SECONDS));
                String expected = switch (status) {
                    case 401, 403 -> "friendai.voice.tts.error.auth";
                    case 429 -> "friendai.voice.tts.error.quota";
                    case 503 -> VoiceErrors.TRY_AGAIN;
                    default -> "friendai.voice.tts.error.failed";
                };
                assertEquals(expected, VoiceErrors.userMessage(error).key());
            }
        }
    }

    @Test
    void aProviderQuotaErrorDiscardsTheClip() throws Exception {
        try (var server = new LoopbackSocket()) {
            var clip = speak(server, Duration.ofSeconds(5));
            try (var peer = server.acceptSpeech()) {
                peer.send(true, 1, """
                        {"type":"error","error":{"code":"insufficient_quota","message":"private"}}
                        """);
                var error = assertThrows(ExecutionException.class, () -> clip.get(5, TimeUnit.SECONDS));
                assertEquals(
                        "friendai.voice.tts.error.quota",
                        VoiceErrors.userMessage(error).key());
            }
        }
    }
}
