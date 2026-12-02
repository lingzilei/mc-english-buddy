package dev.friendai.features.speech.live;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Base64;

/** JSON and PCM16 at the GPT-Live WebSocket boundary. No audio or transcript is logged here. */
final class GptLiveWire {
    private GptLiveWire() {}

    static String start(String model, String voice, String instructions) {
        JsonObject format = new JsonObject();
        format.addProperty("type", "audio/pcm");
        format.addProperty("rate", GptLiveSession.SAMPLE_RATE);
        JsonObject output = new JsonObject();
        output.addProperty("voice", voice);
        JsonObject audio = new JsonObject();
        audio.add("format", format);
        audio.add("output", output);
        JsonObject delegation = new JsonObject();
        delegation.addProperty("type", "client");
        JsonObject session = new JsonObject();
        session.addProperty("model", model);
        session.addProperty("instructions", instructions);
        session.add("audio", audio);
        session.add("delegation", delegation);
        JsonObject body = new JsonObject();
        body.addProperty("type", "session.start");
        body.add("session", session);
        return body.toString();
    }

    static String audio(byte[] pcm) {
        if (pcm.length == 0 || (pcm.length & 1) != 0) {
            throw new IllegalArgumentException("GPT-Live input must contain complete PCM16 samples");
        }
        JsonObject body = new JsonObject();
        body.addProperty("type", "session.input_audio.append");
        body.addProperty("audio", Base64.getEncoder().encodeToString(pcm));
        return body.toString();
    }

    static void receive(
            String event, boolean media, GptLiveSession.Listener listener, Runnable ready, CloseEvent closed) {
        JsonObject body = JsonParser.parseString(event).getAsJsonObject();
        String type = body.get("type").getAsString();
        if (!media && !type.equals("session.closed") && !type.equals("error")) {
            return;
        }
        switch (type) {
            case "session.started" -> ready.run();
            case "session.output_audio.delta" -> {
                byte[] pcm = Base64.getDecoder().decode(body.get("delta").getAsString());
                if (pcm.length == 0 || (pcm.length & 1) != 0) {
                    throw new IllegalArgumentException("GPT-Live output must contain complete PCM16 samples");
                }
                listener.audio(pcm);
            }
            case "session.input_transcript.delta" ->
                listener.inputTranscript(body.get("delta").getAsString());
            case "session.output_transcript.delta" ->
                listener.outputTranscript(body.get("delta").getAsString());
            case "session.delegation.created" -> listener.delegation();
            case "session.closed" -> {
                JsonObject usage = body.getAsJsonObject("usage");
                closed.receive(
                        usage == null || !usage.has("seconds")
                                ? null
                                : usage.get("seconds").getAsDouble());
            }
            case "error" -> throw new IllegalStateException("GPT-Live rejected a session event");
            default -> {
                // Forward-compatible: status snapshots carry no audio or completion result.
            }
        }
    }

    @FunctionalInterface
    interface CloseEvent {
        void receive(Double seconds);
    }
}
