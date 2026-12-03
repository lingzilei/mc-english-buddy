package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class LiveGameContextTest {
    @Test
    void summarizesTheAvailableGameFactsInEnglish() {
        assertEquals(
                "Minecraft: night in plains (overworld). Your owner Alex has health 14/20, food 8/20 and is holding iron sword; off hand: shield."
                        + " Nearby monsters: zombie, creeper (within 8 blocks: zombie). Nearby animals: cow."
                        + " You (the companion): thinking."
                        + " Recent player chat: \"Let's build a shelter.\" Recent companion chat: \"I found wood.\"",
                snapshot("night", "plains", 14, "zombie", "Let's build a shelter.", "I found wood.")
                        .summary());
    }

    @Test
    void truncatesLongUnicodeChatWithoutSplittingCharactersOrLosingCoreFacts() {
        String summary = snapshot("night", "plains", 14, "zombie", "🐮".repeat(800), "I found wood.")
                .summary();
        assertTrue(summary.startsWith(
                "Minecraft: night in plains (overworld). Your owner Alex has health 14/20, food 8/20"));
        assertTrue(summary.contains("🐮".repeat(20)));
        assertTrue(summary.contains("…"));
        assertTrue(summary.contains("\"I found wood.\""));
        assertTrue(summary.codePointCount(0, summary.length()) <= 600);
        assertFalse(summary.codePoints().anyMatch(c -> c >= 0xD800 && c <= 0xDFFF));
    }

    @Test
    void boundsTheWholeSummaryEvenWithUnusuallyLongRegistryNames() {
        String longName = "long registry name ".repeat(20);
        String summary = new LiveGameContext.Snapshot(
                        "Alex",
                        "no daylight cycle",
                        longName,
                        longName,
                        14,
                        20,
                        8,
                        longName,
                        longName,
                        List.of(longName),
                        List.of(longName),
                        List.of(longName),
                        longName,
                        "found wood ".repeat(20),
                        "stay near me ".repeat(20))
                .summary();
        assertEquals(600, summary.codePointCount(0, summary.length()));
        assertTrue(summary.contains("Your owner Alex has health 14/20, food 8/20"));
        assertTrue(summary.contains("Recent player chat: \"found wood"));
        assertTrue(summary.contains("Recent companion chat: \"stay near me"));
        assertTrue(summary.endsWith("…\""));
    }

    @Test
    void samplesOnlyWhileLiveAndPublishesAtTwentySecondsOrOnSignificantChanges() {
        var context = new LiveGameContext();
        var observed = new AtomicReference<>(snapshot("day", "plains", 20, "", "", ""));
        var sent = new ArrayList<String>();
        context.update(
                false,
                0,
                () -> {
                    throw new AssertionError("Sampled while closed");
                },
                sent::add);
        context.update(true, 1_000, observed::get, sent::add);
        context.update(true, 20_500, observed::get, sent::add);
        assertEquals(1, sent.size());
        context.update(true, 21_000, observed::get, sent::add);
        assertEquals(2, sent.size());

        observed.set(snapshot("night", "plains", 20, "", "", ""));
        context.update(
                true,
                21_100,
                () -> {
                    throw new AssertionError("Sampled before the next interval");
                },
                sent::add);
        context.update(true, 21_500, observed::get, sent::add);
        assertEquals(3, sent.size(), "Darkness should prompt an immediate update");
        assertTrue(sent.get(2).contains("night in plains"));
        observed.set(snapshot("night", "plains", 18, "", "", ""));
        context.update(true, 22_000, observed::get, sent::add);
        assertTrue(sent.get(3).contains("Your owner Alex has health 18/20"));
        observed.set(snapshot("night", "forest", 18, "", "", ""));
        context.update(true, 22_500, observed::get, sent::add);
        assertTrue(sent.get(4).contains("night in forest"));
        observed.set(snapshot("night", "forest", 18, "zombie", "", ""));
        context.update(true, 23_000, observed::get, sent::add);
        assertTrue(sent.get(5).contains("within 8 blocks: zombie"));
        context.update(true, 23_500, observed::get, sent::add);
        assertEquals(6, sent.size());

        context.update(false, 24_000, observed::get, sent::add);
        assertEquals(6, sent.size());
        context.update(true, 24_500, observed::get, sent::add);
        assertEquals(7, sent.size());
    }

    @Test
    void aKnownMonsterEnteringCloseRangeChangesThePublishedText() {
        var context = new LiveGameContext();
        var sent = new ArrayList<String>();
        context.update(true, 0, () -> snapshot("day", "plains", 20, "", "", ""), sent::add);
        context.update(true, 500, () -> snapshot("day", "plains", 20, "zombie", "", ""), sent::add);
        assertEquals(2, sent.size());
        assertTrue(sent.getFirst().contains("Nearby monsters: zombie, creeper."));
        assertTrue(sent.getLast().contains("within 8 blocks: zombie"));
    }

    private static LiveGameContext.Snapshot snapshot(
            String light, String biome, float health, String closeHostile, String playerChat, String companionChat) {
        return new LiveGameContext.Snapshot(
                "Alex",
                light,
                biome,
                "overworld",
                health,
                20,
                8,
                "iron sword",
                "shield",
                List.of("zombie", "creeper"),
                List.of("cow"),
                closeHostile.isEmpty() ? List.of() : List.of(closeHostile),
                "thinking",
                playerChat,
                companionChat);
    }
}
