package dev.friendai.agent.perception;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The owner's own progress, for a companion that guides a new player: what their backpack holds, summed per item, and
 * which steps of the vanilla beginner route they have reached. Pure data with no Minecraft types; text is English and
 * LLM-facing. Only the owner's own focus carries it, so a guest's backpack never reaches the owner's turns.
 *
 * <p>Budget: each of the two lines is at most {@link #MAX_LINE_CHARS} characters and the backpack names at most
 * {@link #MAX_ITEM_KINDS} kinds, so the summary adds about 600 characters (roughly 150 tokens) to a turn.
 */
public record OwnerProgress(List<ItemCount> items, List<String> done, List<String> next) {
    /** Most item kinds named in the backpack line; the rest are counted, not named. */
    public static final int MAX_ITEM_KINDS = 12;
    /** Most route steps listed as not reached yet, in route order. */
    public static final int MAX_NEXT = 3;
    /** Longest backpack line and longest progress line. */
    public static final int MAX_LINE_CHARS = 300;

    /** One item kind and how many the backpack holds in total. */
    public record ItemCount(String item, int count) {}

    /** Where the adapter reads a milestone from. */
    public enum Source {
        /** A vanilla advancement id is done. */
        ADVANCEMENT,
        /** The player crafted (or smelted) the item at least once. */
        CRAFTED,
        /** The player picked up an item of this item tag at least once. */
        PICKED_UP_TAG
    }

    /** One step of the beginner route. */
    public record Milestone(String label, Source source, String id) {}

    /**
     * The beginner route in the order a new survival player usually meets it. Advancements are used where vanilla has
     * one; wood, the wooden pickaxe and the furnace have none, so the statistics stand in for them.
     */
    public static final List<Milestone> BEGINNER_ROUTE = List.of(
            new Milestone("wood", Source.PICKED_UP_TAG, "minecraft:logs"),
            new Milestone("crafting table", Source.ADVANCEMENT, "minecraft:story/root"),
            new Milestone("wooden pickaxe", Source.CRAFTED, "minecraft:wooden_pickaxe"),
            new Milestone("stone", Source.ADVANCEMENT, "minecraft:story/mine_stone"),
            new Milestone("stone pickaxe", Source.ADVANCEMENT, "minecraft:story/upgrade_tools"),
            new Milestone("furnace", Source.CRAFTED, "minecraft:furnace"),
            new Milestone("slept in a bed", Source.ADVANCEMENT, "minecraft:adventure/sleep_in_bed"),
            new Milestone("iron ingot", Source.ADVANCEMENT, "minecraft:story/smelt_iron"),
            new Milestone("iron pickaxe", Source.ADVANCEMENT, "minecraft:story/iron_tools"),
            new Milestone("iron armor", Source.ADVANCEMENT, "minecraft:story/obtain_armor"),
            new Milestone("diamonds", Source.ADVANCEMENT, "minecraft:story/mine_diamond"),
            new Milestone("Nether", Source.ADVANCEMENT, "minecraft:story/enter_the_nether"));

    public OwnerProgress {
        items = List.copyOf(items);
        done = List.copyOf(done);
        next = List.copyOf(next);
    }

    /**
     * Builds the summary from per-item totals and a test for each route step.
     *
     * @param totals item name to the total count in the backpack; zero and negative counts are ignored
     * @param reached whether the player has reached a step of {@link #BEGINNER_ROUTE}
     */
    public static OwnerProgress of(Map<String, Integer> totals, Predicate<Milestone> reached) {
        List<ItemCount> items = totals.entrySet().stream()
                .filter(entry -> entry.getValue() != null && entry.getValue() > 0)
                .map(entry -> new ItemCount(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingInt(ItemCount::count).reversed().thenComparing(ItemCount::item))
                .toList();
        List<String> done = new ArrayList<>();
        List<String> next = new ArrayList<>();
        for (Milestone step : BEGINNER_ROUTE) {
            if (reached.test(step)) {
                done.add(step.label());
            } else if (next.size() < MAX_NEXT) {
                next.add(step.label());
            }
        }
        return new OwnerProgress(items, done, next);
    }

    /** The two indented prompt lines, each starting with a newline. */
    public String toPromptText() {
        return "\n  backpack: " + backpack() + "\n  progress: " + progress();
    }

    private String backpack() {
        if (items.isEmpty()) return "empty";
        int named = Math.min(items.size(), MAX_ITEM_KINDS);
        while (true) {
            StringBuilder line = new StringBuilder();
            for (int i = 0; i < named; i++) {
                if (i > 0) line.append(", ");
                line.append(items.get(i).item()).append(' ').append(items.get(i).count());
            }
            int hidden = items.size() - named;
            if (hidden > 0) line.append(" (+").append(hidden).append(" more kinds)");
            if (line.length() <= MAX_LINE_CHARS || named == 1) return clip(line.toString());
            named--;
        }
    }

    private String progress() {
        String reached = done.isEmpty() ? "nothing on the beginner route yet" : "done " + String.join(", ", done);
        String rest = next.isEmpty() ? "" : "; not yet " + String.join(", ", next);
        return clip(reached + rest);
    }

    private static String clip(String line) {
        return line.length() <= MAX_LINE_CHARS ? line : line.substring(0, MAX_LINE_CHARS - 1) + "…";
    }
}
