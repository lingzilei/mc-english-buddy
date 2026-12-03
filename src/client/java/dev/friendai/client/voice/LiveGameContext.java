package dev.friendai.client.voice;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Samples the active voice session's gameplay context and publishes only meaningful updates. */
final class LiveGameContext {
    static final int CLOSE_HOSTILE_RADIUS = 8;
    static final int CHAT_LINE_LIMIT = 72;
    private static final long SAMPLE_INTERVAL_MS = 500;
    private static final long PUBLISH_INTERVAL_MS = 20_000;
    private static final int SUMMARY_LIMIT = 600;

    private Snapshot previous;
    private long sampleAt;
    private long publishAt;

    void update(boolean live, long now, Supplier<Snapshot> observe, Consumer<String> publish) {
        if (!live) {
            previous = null;
            return;
        }
        if (previous != null && now < sampleAt) return;
        sampleAt = now + SAMPLE_INTERVAL_MS;
        Snapshot current = observe.get();
        if (previous == null || now >= publishAt || current.changedSince(previous)) {
            publish.accept(current.summary());
            publishAt = now + PUBLISH_INTERVAL_MS;
        }
        previous = current;
    }

    record Snapshot(
            String ownerName,
            String light,
            String biome,
            String dimension,
            float health,
            float maxHealth,
            int food,
            String mainHand,
            String offHand,
            List<String> monsters,
            List<String> animals,
            List<String> closeHostiles,
            String companion,
            String playerChat,
            String companionChat) {
        boolean changedSince(Snapshot earlier) {
            return !light.equals(earlier.light)
                    || !biome.equals(earlier.biome)
                    || !dimension.equals(earlier.dimension)
                    || health < earlier.health
                    || !closeHostiles.equals(earlier.closeHostiles);
        }

        String summary() {
            StringBuilder text = new StringBuilder("Minecraft: ")
                    .append(light)
                    .append(" in ")
                    .append(shorten(biome, 40))
                    .append(" (")
                    .append(shorten(dimension, 28))
                    .append("). Your owner ")
                    .append(ownerName)
                    .append(" has health ")
                    .append(healthText(health))
                    .append('/')
                    .append(healthText(maxHealth))
                    .append(", food ")
                    .append(food)
                    .append("/20 and is holding ")
                    .append(shorten(mainHand, 36));
            if (!offHand.isEmpty()) text.append("; off hand: ").append(shorten(offHand, 36));
            text.append(". Nearby monsters: ").append(creatures(monsters));
            if (!closeHostiles.isEmpty()) {
                text.append(" (within ")
                        .append(CLOSE_HOSTILE_RADIUS)
                        .append(" blocks: ")
                        .append(shorten(String.join(", ", closeHostiles), 36))
                        .append(')');
            }
            text.append(". Nearby animals: ").append(creatures(animals)).append('.');
            if (!companion.isEmpty())
                text.append(" You (the companion): ")
                        .append(shorten(companion, 48))
                        .append('.');
            appendRecentChat(text);
            return shorten(text.toString(), SUMMARY_LIMIT);
        }

        private void appendRecentChat(StringBuilder text) {
            String playerLabel = " Recent player chat: \"";
            String companionLabel = " Recent companion chat: \"";
            int budget = SUMMARY_LIMIT - text.codePointCount(0, text.length());
            if (!playerChat.isEmpty()) budget -= playerLabel.length() + 1;
            if (!companionChat.isEmpty()) budget -= companionLabel.length() + 1;
            if (budget < 2) return;

            if (!playerChat.isEmpty()) {
                int available = companionChat.isEmpty() ? budget : budget / 2;
                String line = shorten(playerChat, Math.min(available, CHAT_LINE_LIMIT));
                text.append(playerLabel).append(line).append('"');
                budget -= line.codePointCount(0, line.length());
            }
            if (!companionChat.isEmpty()) {
                text.append(companionLabel)
                        .append(shorten(companionChat, Math.min(budget, CHAT_LINE_LIMIT)))
                        .append('"');
            }
        }

        private static String creatures(List<String> creatures) {
            return creatures.isEmpty() ? "none observed" : shorten(String.join(", ", creatures), 56);
        }

        private static String healthText(float value) {
            return value == (int) value ? Integer.toString((int) value) : Float.toString(Math.round(value * 10) / 10F);
        }
    }

    static String shorten(String text, int limit) {
        if (text.codePointCount(0, text.length()) <= limit) return text;
        return text.substring(0, text.offsetByCodePoints(0, limit - 1)) + "…";
    }
}
