package dev.friendai.protocol.speech;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolBodyWriter;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewBodies;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

final class CompanionSpeechProtocolViewCodecTest {
    @Test
    void emotionCuesCarryDistinctDeliveryOnBothSpeechOperations() {
        UUID id = UUID.randomUUID();
        String text = "Well done! Run!";
        List<Cue> cues = List.of(new Cue(0, SpeechEmotion.PROUD), new Cue(11, SpeechEmotion.URGENT));
        var reply = new CompanionSpeechView("Ada", text, id, id, 16, true, false, cues);
        byte[] frame = CompanionSpeechProtocolViewCodec.encode(reply);
        assertEquals(reply, body(CompanionSpeechProtocolViewCodec.decode(frame)));
        frame[frame.length - 1] = (byte) 255;
        assertEquals(
                new DecodeResult.Malformed<>(DecodeResult.Reason.INVALID_FIELD),
                CompanionSpeechProtocolViewCodec.decode(frame));

        var stream = new CompanionSpeechStreamView("Ada", text, id, id, 16, 1, 1, 0, true, true, false, cues);
        assertEquals(
                stream,
                body(CompanionSpeechProtocolViewCodec.decodeStream(
                        CompanionSpeechProtocolViewCodec.encodeStream(stream))));
    }

    @ParameterizedTest
    @EnumSource(SpeechEmotion.class)
    void everyCurrentStyleSurvivesEncodingAndDecoding(SpeechEmotion emotion) {
        UUID id = UUID.randomUUID();
        var cues = List.of(new Cue(0, emotion));
        var reply = new CompanionSpeechView("Ada", "Hi!", id, id, 16, false, false, cues);
        assertEquals(
                reply, body(CompanionSpeechProtocolViewCodec.decode(CompanionSpeechProtocolViewCodec.encode(reply))));
    }

    @ParameterizedTest
    @CsvSource({"3,AMUSED", "5,FRIENDLY", "7,CONCERNED", "9,FEARFUL", "11,REASSURING", "14,FRIENDLY"})
    void earlierCueIdsDecodeOnBothSpeechOperations(int earlierId, String expected) {
        UUID id = UUID.randomUUID();
        var cues = List.of(new Cue(0, SpeechEmotion.CALM));
        var reply = new CompanionSpeechView("Ada", "Hi!", id, id, 16, false, false, cues);
        byte[] frame = CompanionSpeechProtocolViewCodec.encode(reply);
        frame[frame.length - 1] = (byte) earlierId;
        var received = (CompanionSpeechView) body(CompanionSpeechProtocolViewCodec.decode(frame));
        assertEquals(expected, received.emotions().getFirst().emotion().name());

        var stream = new CompanionSpeechStreamView("Ada", "Hi!", id, id, 16, 1, 1, 0, true, false, false, cues);
        byte[] streamFrame = CompanionSpeechProtocolViewCodec.encodeStream(stream);
        streamFrame[streamFrame.length - 1] = (byte) earlierId;
        var receivedStream =
                (CompanionSpeechStreamView) body(CompanionSpeechProtocolViewCodec.decodeStream(streamFrame));
        assertEquals(received.emotions(), receivedStream.emotions());
    }

    @Test
    void legacyFramesWithAndWithoutOptionsHaveNoCuesAndPeersMustNegotiateTheExtension() {
        UUID id = UUID.randomUUID();
        for (boolean options : List.of(false, true)) {
            ProtocolBodyWriter oldBody = new ProtocolBodyWriter(64);
            oldBody.writeString("Ada", 64);
            oldBody.writeString("Hi!", 2_000);
            oldBody.writeUuid(id);
            oldBody.writeUuid(id);
            oldBody.writeInt(16);
            if (options) oldBody.writeUnsignedByte(3);
            byte[] oldFrame = ProtocolViewBodies.encode(ProtocolFamily.SPEECH, 128, 0, oldBody.toByteArray());
            var reply = new CompanionSpeechView("Ada", "Hi!", id, id, 16, options, options);
            assertArrayEquals(oldFrame, CompanionSpeechProtocolViewCodec.encode(reply));
            var legacy = (CompanionSpeechView) body(CompanionSpeechProtocolViewCodec.decode(oldFrame));
            assertEquals(List.of(), legacy.emotions());
            var frame = new CompanionSpeechStreamView("Ada", "Hi!", id, id, 16, 1, 1, 0, true, options, options);
            var legacyStream = (CompanionSpeechStreamView) body(CompanionSpeechProtocolViewCodec.decodeStream(
                    CompanionSpeechProtocolViewCodec.encodeStream(frame)));
            assertEquals(List.of(), legacyStream.emotions());
        }
        var build = ProtocolCapabilities.friendai();
        var old = ProtocolCapabilities.of("friendai:speech", ProtocolCapabilities.SPEECH_OPTIONS);
        assertEquals(old, build.negotiatedWith(old));
        assertEquals(true, build.negotiatedWith(build).supports(ProtocolCapabilities.SPEECH_EMOTIONS));
    }

    private static Object body(DecodeResult<?> result) {
        return ((ProtocolView<?>)
                        assertInstanceOf(DecodeResult.Valid.class, result).value())
                .value();
    }

    @Test
    void framesAddressedSpeechAndRejectsNegativeRange() {
        CompanionSpeechView view =
                new CompanionSpeechView("Ada", "Здравствуйте", UUID.randomUUID(), UUID.randomUUID(), 16);
        byte[] encoded = CompanionSpeechProtocolViewCodec.encode(view, 29);

        DecodeResult.Valid<ProtocolView<CompanionSpeechView>> decoded =
                assertInstanceOf(DecodeResult.Valid.class, CompanionSpeechProtocolViewCodec.decode(encoded));
        assertEquals(29, decoded.value().requestId());
        assertEquals(view, decoded.value().value());

        byte[] negativeRange = encoded.clone();
        int rangeStart = 15
                + Short.BYTES
                + "Ada".getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                + Short.BYTES
                + "Здравствуйте".getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                + 4 * Long.BYTES;
        java.util.Arrays.fill(negativeRange, rangeStart, rangeStart + Integer.BYTES, (byte) 0xff);
        assertInstanceOf(DecodeResult.Malformed.class, CompanionSpeechProtocolViewCodec.decode(negativeRange));
    }

    @Test
    void roundTripsOwnerAndHintOptionsOnBothKindsOfSpeech() {
        UUID owner = UUID.randomUUID();
        UUID companion = UUID.randomUUID();
        var reply = new CompanionSpeechView("Ada", "Bring a torch. [火把]", owner, companion, 64, true, true);
        var replyDecoded = assertInstanceOf(
                DecodeResult.Valid.class,
                CompanionSpeechProtocolViewCodec.decode(CompanionSpeechProtocolViewCodec.encode(reply)));
        assertEquals(reply, ((ProtocolView<?>) replyDecoded.value()).value());
        var sentence =
                new CompanionSpeechStreamView("Ada", reply.text(), owner, companion, 64, 1, 2, 0, true, true, true);
        var sentenceDecoded = assertInstanceOf(
                DecodeResult.Valid.class,
                CompanionSpeechProtocolViewCodec.decodeStream(CompanionSpeechProtocolViewCodec.encodeStream(sentence)));
        assertEquals(sentence, ((ProtocolView<?>) sentenceDecoded.value()).value());
    }
}
