package dev.friendai.protocol.speech;

import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A bounded speech event addressed to one authenticated client. */
public record CompanionSpeechView(
        String companion,
        String text,
        UUID addressee,
        UUID companionId,
        int audibleRange,
        boolean privateOwner,
        boolean chineseHints,
        List<Cue> emotions) {
    public CompanionSpeechView(String companion, String text, UUID addressee, UUID companionId, int audibleRange) {
        this(companion, text, addressee, companionId, audibleRange, false, false);
    }

    public CompanionSpeechView(
            String companion,
            String text,
            UUID addressee,
            UUID companionId,
            int audibleRange,
            boolean privateOwner,
            boolean chineseHints) {
        this(companion, text, addressee, companionId, audibleRange, privateOwner, chineseHints, List.of());
    }

    public CompanionSpeechView {
        Objects.requireNonNull(companion);
        Objects.requireNonNull(text);
        Objects.requireNonNull(addressee);
        Objects.requireNonNull(companionId);
        emotions = Cue.checked(text, emotions);
        if (audibleRange < 0 || audibleRange > CompanionSpeechProtocolViewCodec.MAX_AUDIBLE_RANGE)
            throw new IllegalArgumentException("audible range out of protocol bounds");
    }
}
