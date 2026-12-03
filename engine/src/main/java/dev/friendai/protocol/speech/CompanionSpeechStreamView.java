package dev.friendai.protocol.speech;

import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One ordered speech sentence of a streamed reply, addressed to one authenticated client. Identity is
 * {@code (streamId, sessionId, sequence)}; the client drops a sentence from another session, a duplicate sequence and
 * keeps {@code last} as the end of the stream. It carries the same audibility fields as a complete speech view.
 */
public record CompanionSpeechStreamView(
        String companion,
        String text,
        UUID addressee,
        UUID companionId,
        int audibleRange,
        long streamId,
        long sessionId,
        long sequence,
        boolean last,
        boolean privateOwner,
        boolean chineseHints,
        List<Cue> emotions) {
    public CompanionSpeechStreamView(
            String companion,
            String text,
            UUID addressee,
            UUID companionId,
            int audibleRange,
            long streamId,
            long sessionId,
            long sequence,
            boolean last) {
        this(companion, text, addressee, companionId, audibleRange, streamId, sessionId, sequence, last, false, false);
    }

    public CompanionSpeechStreamView(
            String companion,
            String text,
            UUID addressee,
            UUID companionId,
            int audibleRange,
            long streamId,
            long sessionId,
            long sequence,
            boolean last,
            boolean privateOwner,
            boolean chineseHints) {
        this(
                companion,
                text,
                addressee,
                companionId,
                audibleRange,
                streamId,
                sessionId,
                sequence,
                last,
                privateOwner,
                chineseHints,
                List.of());
    }

    public CompanionSpeechStreamView {
        Objects.requireNonNull(companion);
        Objects.requireNonNull(text);
        Objects.requireNonNull(addressee);
        Objects.requireNonNull(companionId);
        emotions = Cue.checked(text, emotions);
        if (audibleRange < 0 || audibleRange > CompanionSpeechProtocolViewCodec.MAX_AUDIBLE_RANGE)
            throw new IllegalArgumentException("audible range out of protocol bounds");
        if (streamId < 1 || sessionId < 1 || sequence < 0) throw new IllegalArgumentException("stream identity");
    }
}
