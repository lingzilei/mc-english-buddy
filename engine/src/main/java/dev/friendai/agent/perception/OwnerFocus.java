package dev.friendai.agent.perception;

import dev.friendai.foundation.body.HungerModel;
import java.util.Locale;

/**
 * Where the speaking player is and what they see, with no Minecraft types. Text is English, LLM-facing.
 * Only a {@link Visibility#VISIBLE} focus carries position, standing, looking, gear, relative, facing,
 * health and body state; the others leave them null or zero and print none of them.
 */
public record OwnerFocus(
        String label,
        Visibility visibility,
        double distance,
        String position,
        String standingOn,
        String lookingAt,
        OwnerGear gear,
        String relative,
        String facing,
        float health,
        float maxHealth,
        int food,
        int armor,
        String bodyState,
        /** What the speaker pointed at when they spoke, or null outside a turn that captured it. */
        String utterance) {

    public enum Visibility {
        VISIBLE,
        OUT_OF_SIGHT,
        OTHER_DIMENSION,
        OFFLINE
    }

    public static OwnerFocus visible(
            String label,
            double distance,
            String position,
            String standingOn,
            String lookingAt,
            OwnerGear gear,
            String relative,
            String facing,
            float health,
            float maxHealth,
            int food,
            int armor,
            String bodyState) {
        return new OwnerFocus(
                label,
                Visibility.VISIBLE,
                distance,
                position,
                standingOn,
                lookingAt,
                gear,
                relative,
                facing,
                health,
                maxHealth,
                food,
                armor,
                bodyState,
                null);
    }

    public static OwnerFocus unavailable(String label, Visibility visibility, double distance) {
        return new OwnerFocus(
                label, visibility, distance, null, null, null, OwnerGear.NOTHING, null, null, 0f, 0f, 0, 0, null, null);
    }

    /** The same focus with the aim the speaker had when they gave the order, rendered as its own line. */
    public OwnerFocus withUtterance(String sentence) {
        return new OwnerFocus(
                label,
                visibility,
                distance,
                position,
                standingOn,
                lookingAt,
                gear,
                relative,
                facing,
                health,
                maxHealth,
                food,
                armor,
                bodyState,
                sentence);
    }

    public String toPromptText() {
        String base = switch (visibility) {
            case OFFLINE -> label + ": offline";
            case OTHER_DIMENSION -> label + ": in another dimension";
            case OUT_OF_SIGHT ->
                label + ": " + blocksAway() + ", out of sight (you cannot see where they stand or look)";
            case VISIBLE ->
                label + ": " + blocksAway() + ", in view"
                        + (relative == null ? "" : " (" + relative + " of you)")
                        + (facing == null ? "" : ", " + facing)
                        + "\n  at: " + position
                        + "\n  standing on: " + standingOn
                        + "\n  looking at" + (utterance == null ? ": " : " now: ") + lookingAt
                        + "\n  holding: " + gear.holding()
                        + "\n  wearing: " + gear.wearing()
                        + (bodyState == null
                                ? ""
                                : "\n  health: " + PerceptionSnapshot.number(health) + "/"
                                        + PerceptionSnapshot.number(maxHealth)
                                        + ", food " + food + "/" + HungerModel.MAX_FOOD + ", armor " + armor
                                        + "\n  body: " + bodyState);
        };
        return utterance == null ? base : base + "\n  when they spoke: " + utterance;
    }

    private String blocksAway() {
        return String.format(Locale.ROOT, "%.1f blocks away", distance);
    }
}
