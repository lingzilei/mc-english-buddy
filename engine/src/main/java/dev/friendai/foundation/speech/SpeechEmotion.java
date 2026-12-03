package dev.friendai.foundation.speech;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/** Delivery of spoken words. Wire IDs are stable across versions. */
public enum SpeechEmotion {
    CALM(0, "Speak with a cool, collected, and composed attitude; keep tone, pitch, and prosody uniform."),
    FRIENDLY(16, "Speak in a pleasant, inviting, and warm tone that sounds sincere and caring."),
    CHEERFUL(1, "Speak in a positive and happy tone."),
    EXCITED(2, "Speak in an upbeat and hopeful tone, as if something great is happening and you are happy about it."),
    AMUSED(3, "Speak lightly and playfully, with a hint of a smile."),
    PROUD(12, "Speak with warm pride and quiet satisfaction."),
    RELIEVED(13, "Speak with an easing, grateful relief, as if a worry just passed."),
    REASSURING(11, "Speak with a sense of caring and understanding, gentle and steady to comfort the listener."),
    CURIOUS(4, "Speak with open, interested curiosity, with a slightly rising, inquisitive tone."),
    SERIOUS(17, "Speak in a strict and firm tone, stiffer and less relaxed, with a firm cadence."),
    SURPRISED(6, "Speak as if caught off guard, with a quick, wide-eyed reaction."),
    DETERMINED(18, "Speak with steady resolve and firm confidence, ready to act."),
    ANGRY(19, "Speak in an angry and annoyed tone."),
    URGENT(8, "Speak quickly and tensely, with a clear sense that something needs to be done right now."),
    CONCERNED(7, "Speak with worried care, with a slightly lower, hesitant tone."),
    FEARFUL(9, "Speak in a scared and nervous tone, with higher pitch, higher vocal energy, and a faster rate."),
    SAD(10, "Speak in a sorrowful tone."),
    DISAPPOINTED(20, "Speak in a low, deflated tone, with quiet letdown."),
    FRUSTRATED(15, "Speak in a tense, irritated tone, as if something keeps going wrong.");

    public static final int MAX_CUES = 32;
    private static final SpeechEmotion[] VALUES = values();
    private final int wireId;
    private final String instructions;

    SpeechEmotion(int wireId, String instructions) {
        this.wireId = wireId;
        this.instructions = instructions;
    }

    public int wireId() {
        return wireId;
    }

    public String instructions() {
        return instructions;
    }

    public String tag() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<SpeechEmotion> byWireId(int id) {
        // IDs 5 and 14 were used for thinking and tired. Preserve the words in those earlier packets.
        if (id == 5 || id == 14) return Optional.of(FRIENDLY);
        for (SpeechEmotion emotion : VALUES) {
            if (emotion.wireId == id) return Optional.of(emotion);
        }
        return Optional.empty();
    }

    public static SpeechEmotion byTag(String tag, SpeechEmotion fallback) {
        String name = tag.strip().toUpperCase(Locale.ROOT);
        for (SpeechEmotion emotion : VALUES) {
            if (emotion.name().equals(name)) return emotion;
        }
        return switch (name) {
            case "PLAYFUL" -> AMUSED;
            case "WORRIED" -> CONCERNED;
            case "SCARED" -> FEARFUL;
            case "COMFORTING" -> REASSURING;
            default -> fallback;
        };
    }

    /** A change in delivery at a UTF-16 character offset in the accompanying, unannotated text. */
    public record Cue(int offset, SpeechEmotion emotion) {
        public Cue {
            Objects.requireNonNull(emotion);
        }

        public static List<Cue> checked(String text, List<Cue> cues) {
            List<Cue> copy = List.copyOf(cues);
            if (copy.size() > MAX_CUES) throw new IllegalArgumentException("too many speech emotion cues");
            int previous = -1;
            for (Cue cue : copy) {
                int offset = cue.offset();
                if ((previous < 0 && offset != 0)
                        || offset <= previous
                        || offset >= text.length()
                        || Character.isLowSurrogate(text.charAt(offset))) {
                    throw new IllegalArgumentException("invalid speech emotion offset");
                }
                previous = offset;
            }
            return copy;
        }
    }
}
