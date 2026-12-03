package dev.friendai.foundation.social;

/** One observed world fact worth mentioning, already stripped of private chat by its producer. */
public record Happening(Kind kind, Importance importance, int tick, String key, String text) {
    /** Older journal records used the owner's point of view. Keep their wording readable to the companion. */
    public String toPromptText() {
        if (kind == Kind.DEATH && text.startsWith("I died")) {
            return "You (the companion) died" + text.substring("I died".length());
        }
        return switch (kind) {
            case DEATH, BIOME, STRUCTURE, IDLE, ADVANCEMENT, RESPAWN, DIMENSION, JOIN -> {
                if (text.startsWith("you are ")) yield "Your owner is " + text.substring("you are ".length());
                if (text.startsWith("you have ")) yield "Your owner has " + text.substring("you have ".length());
                yield text.startsWith("you ") ? "Your owner " + text.substring("you ".length()) : text;
            }
            case LOW_HEALTH -> text.equals("your health is low") ? "Your owner has low health" : text;
            case HUNGER -> text.equals("your hunger bar is low") ? "Your owner has a low hunger bar" : text;
            default -> text;
        };
    }

    public enum Kind {
        ADVANCEMENT,
        DEATH,
        RESPAWN,
        DIMENSION,
        JOIN,
        LEAVE,
        TASK_FINISHED,
        PLAN_BLOCKED,
        TRUST_REQUEST,
        DUSK,
        LOW_HEALTH,
        HUNGER,
        BIOME,
        STRUCTURE,
        IDLE,
        /**
         * A place the companion wrote down on its own, such as the owner's home. It is told once and never stored in
         * the journal; the kind gives it its own pace among proactive lines.
         */
        PLACE;

        public boolean situation() {
            return switch (this) {
                case DUSK, LOW_HEALTH, HUNGER, BIOME, STRUCTURE, IDLE -> true;
                default -> false;
            };
        }
    }

    public enum Importance {
        LOW,
        NORMAL,
        HIGH
    }
}
