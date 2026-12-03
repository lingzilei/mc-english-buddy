package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OwnerProgressTest {
    @Test
    void theBackpackIsSummedPerItemLargestFirst() {
        OwnerProgress progress = OwnerProgress.of(Map.of("cobblestone", 2, "oak_log", 7, "torch", 0), step -> false);

        assertTrue(
                progress.toPromptText().startsWith("\n  backpack: oak_log 7, cobblestone 2\n"),
                progress.toPromptText());
    }

    @Test
    void aFullBackpackNamesAtMostTwelveKindsAndCountsTheRest() {
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (int i = 0; i < 30; i++) totals.put("item_" + (char) ('a' + i % 26) + i, 64 - i);

        String backpack = backpackLine(OwnerProgress.of(totals, step -> false));

        assertEquals(OwnerProgress.MAX_ITEM_KINDS, backpack.split(", ").length, backpack);
        assertTrue(backpack.endsWith(" (+18 more kinds)"), backpack);
    }

    @Test
    void longItemNamesStayWithinTheLineBudget() {
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (int i = 0; i < 12; i++) totals.put("some_modded_namespace:very_long_item_name_number_" + i, 10 + i);

        String backpack = backpackLine(OwnerProgress.of(totals, step -> false));

        assertTrue(backpack.length() <= OwnerProgress.MAX_LINE_CHARS, backpack.length() + ": " + backpack);
        assertTrue(backpack.contains(" more kinds)"), "the dropped kinds are still counted: " + backpack);
    }

    @Test
    void progressListsReachedStepsAndOnlyTheNextThree() {
        Set<String> reached = Set.of("wood", "crafting table", "furnace");

        OwnerProgress progress = OwnerProgress.of(Map.of(), step -> reached.contains(step.label()));

        assertEquals(List.of("wood", "crafting table", "furnace"), progress.done());
        assertTrue(
                progress.toPromptText()
                        .endsWith("\n  progress: done wood, crafting table, furnace;"
                                + " not yet wooden pickaxe, stone, stone pickaxe"),
                progress.toPromptText());
    }

    @Test
    void aNewPlayerHasAnEmptyBackpackAndNothingReached() {
        assertEquals(
                "\n  backpack: empty\n  progress: nothing on the beginner route yet; not yet wood, crafting table,"
                        + " wooden pickaxe",
                OwnerProgress.of(Map.of(), step -> false).toPromptText());
    }

    @Test
    void theWholeSummaryStaysWithinTwoLineBudgets() {
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (int i = 0; i < 36; i++) totals.put("namespace_with_a_long_name:item_" + i, 64);

        String text = OwnerProgress.of(totals, step -> true).toPromptText();

        assertTrue(text.length() <= 2 * OwnerProgress.MAX_LINE_CHARS + 30, text.length() + ": " + text);
    }

    @Test
    void theOwnersFocusPrintsProgressLast() {
        OwnerFocus focus = OwnerFocus.unavailable("Your owner", OwnerFocus.Visibility.OUT_OF_SIGHT, 40)
                .withProgress(OwnerProgress.of(Map.of("oak_log", 3), step -> false));

        assertTrue(
                focus.toPromptText()
                        .endsWith(
                                "out of sight (you cannot see where they stand or look)\n  backpack: oak_log 3"
                                        + "\n  progress: nothing on the beginner route yet; not yet wood, crafting table, wooden pickaxe"),
                focus.toPromptText());
    }

    private static String backpackLine(OwnerProgress progress) {
        String text = progress.toPromptText();
        return text.substring("\n  backpack: ".length(), text.indexOf("\n  progress: "));
    }
}
