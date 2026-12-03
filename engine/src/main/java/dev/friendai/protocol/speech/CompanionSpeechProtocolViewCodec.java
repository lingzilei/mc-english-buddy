package dev.friendai.protocol.speech;

import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolBodyReader;
import dev.friendai.protocol.ProtocolBodyWriter;
import dev.friendai.protocol.ProtocolDataException;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.ProtocolViewBodies;
import java.util.ArrayList;
import java.util.List;

/** Bounded companion-speech event codec using the common speech family frame. */
public final class CompanionSpeechProtocolViewCodec {
    public static final int MAX_FRAME_BYTES = 16_384;
    public static final int MAX_COMPANION_BYTES = 64;
    public static final int MAX_TEXT_BYTES = 2_000;
    public static final int MAX_AUDIBLE_RANGE = 128;
    /** The operation id of a streamed speech sentence, distinct from the complete view's 128. */
    public static final int STREAM_OPERATION = 129;

    private static final int PRIVATE_OWNER = 1;
    private static final int CHINESE_HINTS = 2;
    private static final int EMOTIONS = 16;

    private CompanionSpeechProtocolViewCodec() {}

    public static byte[] encode(CompanionSpeechView view) {
        return encode(view, 0);
    }

    public static byte[] encode(CompanionSpeechView view, long requestId) {
        if (view.audibleRange() > MAX_AUDIBLE_RANGE) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        ProtocolBodyWriter body = new ProtocolBodyWriter(MAX_FRAME_BYTES - 15);
        body.writeString(view.companion(), MAX_COMPANION_BYTES);
        body.writeString(view.text(), MAX_TEXT_BYTES);
        body.writeUuid(view.addressee());
        body.writeUuid(view.companionId());
        body.writeInt(view.audibleRange());
        writeOptions(body, view.privateOwner(), view.chineseHints(), view.emotions());
        return ProtocolViewBodies.encode(ProtocolFamily.SPEECH, 128, requestId, body.toByteArray());
    }

    public static byte[] encodeStream(CompanionSpeechStreamView view) {
        return encodeStream(view, 0);
    }

    public static byte[] encodeStream(CompanionSpeechStreamView view, long requestId) {
        if (view.audibleRange() > MAX_AUDIBLE_RANGE) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        ProtocolBodyWriter body = new ProtocolBodyWriter(MAX_FRAME_BYTES - 15);
        body.writeString(view.companion(), MAX_COMPANION_BYTES);
        body.writeString(view.text(), MAX_TEXT_BYTES);
        body.writeUuid(view.addressee());
        body.writeUuid(view.companionId());
        body.writeInt(view.audibleRange());
        body.writeLong(view.streamId());
        body.writeLong(view.sessionId());
        body.writeLong(view.sequence());
        body.writeBoolean(view.last());
        writeOptions(body, view.privateOwner(), view.chineseHints(), view.emotions());
        return ProtocolViewBodies.encode(ProtocolFamily.SPEECH, STREAM_OPERATION, requestId, body.toByteArray());
    }

    public static DecodeResult<ProtocolView<CompanionSpeechStreamView>> decodeStream(byte[] encoded) {
        return ProtocolViewBodies.decode(
                encoded, ProtocolFamily.SPEECH, STREAM_OPERATION, CompanionSpeechProtocolViewCodec::decodeStreamBody);
    }

    public static DecodeResult<ProtocolView<CompanionSpeechView>> decode(byte[] encoded) {
        return ProtocolViewBodies.decode(
                encoded, ProtocolFamily.SPEECH, 128, CompanionSpeechProtocolViewCodec::decodeBody);
    }

    private static CompanionSpeechStreamView decodeStreamBody(ProtocolBodyReader body) {
        String companion = body.readString(MAX_COMPANION_BYTES);
        String text = body.readString(MAX_TEXT_BYTES);
        var addressee = body.readUuid();
        var companionId = body.readUuid();
        int range = body.readInt();
        if (range < 0 || range > MAX_AUDIBLE_RANGE) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        long streamId = body.readLong();
        long sessionId = body.readLong();
        long sequence = body.readLong();
        boolean last = body.readBoolean();
        int options = readOptions(body);
        return new CompanionSpeechStreamView(
                companion,
                text,
                addressee,
                companionId,
                range,
                streamId,
                sessionId,
                sequence,
                last,
                (options & PRIVATE_OWNER) != 0,
                (options & CHINESE_HINTS) != 0,
                readEmotions(body, options));
    }

    private static CompanionSpeechView decodeBody(ProtocolBodyReader body) {
        String companion = body.readString(MAX_COMPANION_BYTES);
        String text = body.readString(MAX_TEXT_BYTES);
        var addressee = body.readUuid();
        var companionId = body.readUuid();
        int range = body.readInt();
        if (range < 0 || range > MAX_AUDIBLE_RANGE) throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        int options = readOptions(body);
        return new CompanionSpeechView(
                companion,
                text,
                addressee,
                companionId,
                range,
                (options & PRIVATE_OWNER) != 0,
                (options & CHINESE_HINTS) != 0,
                readEmotions(body, options));
    }

    private static void writeOptions(
            ProtocolBodyWriter body, boolean privateOwner, boolean chineseHints, List<Cue> emotions) {
        int options = (privateOwner ? PRIVATE_OWNER : 0) | (chineseHints ? CHINESE_HINTS : 0);
        if (!emotions.isEmpty()) options |= EMOTIONS;
        if (options != 0) body.writeUnsignedByte(options);
        if (!emotions.isEmpty()) {
            body.writeUnsignedByte(emotions.size());
            for (Cue cue : emotions) {
                body.writeUnsignedShort(cue.offset());
                body.writeUnsignedByte(cue.emotion().wireId());
            }
        }
    }

    private static int readOptions(ProtocolBodyReader body) {
        int options = body.hasRemaining() ? body.readUnsignedByte() : 0;
        if ((options & ~(PRIVATE_OWNER | CHINESE_HINTS | EMOTIONS)) != 0)
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        return options;
    }

    private static List<Cue> readEmotions(ProtocolBodyReader body, int options) {
        if ((options & EMOTIONS) == 0) return List.of();
        int count = body.readUnsignedByte();
        if (count < 1 || count > SpeechEmotion.MAX_CUES)
            throw new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD);
        List<Cue> cues = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int offset = body.readUnsignedShort();
            SpeechEmotion emotion = SpeechEmotion.byWireId(body.readUnsignedByte())
                    .orElseThrow(() -> new ProtocolDataException(DecodeResult.Reason.INVALID_FIELD));
            cues.add(new Cue(offset, emotion));
        }
        return cues;
    }
}
