package dev.friendai.features.cooking.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.item.FuelTimings;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/** What may be burned, how long it burns, and which items of an inventory cover a job without wasting valuables. */
public final class FuelPolicy {
    /** Stacks chosen for a job: copies with the counts to take, and the ticks they cover together. */
    public record FuelPick(List<ItemStack> stacks, int ticksCovered) {
        public FuelPick {
            stacks = List.copyOf(stacks);
        }

        public static FuelPick empty() {
            return new FuelPick(List.of(), 0);
        }
    }
    /**
     * Fuels the companion may burn unasked, cheapest first. Valuable items (tools, boats, blocks of metal) are
     * never on this list; only an explicit {@code fuel} argument reaches them.
     */
    private static final List<Supplier<Optional<ItemMatcher>>> CHEAP = List.of(
            () -> ItemMatcher.parse("minecraft:coal"),
            () -> ItemMatcher.parse("minecraft:charcoal"),
            () -> ItemMatcher.parse("minecraft:coal_block"),
            () -> ItemMatcher.parse("minecraft:dried_kelp_block"),
            () -> ItemMatcher.parse("#minecraft:planks"),
            () -> ItemMatcher.parse("minecraft:stick"),
            () -> ItemMatcher.parse("#minecraft:logs"),
            () -> ItemMatcher.parse("minecraft:bamboo"),
            () -> ItemMatcher.parse("#minecraft:wooden_slabs"));

    private FuelPolicy() {}

    public static boolean isFuel(ItemStack stack) {
        return FuelTimings.isFuel(stack);
    }

    /** How many ticks one item of this stack burns; 0 when it is not a fuel. */
    public static int burnTicks(ServerLevel level, BlockPos furnacePos, ItemStack stack) {
        return FuelTimings.burnTicks(level, furnacePos, stack);
    }

    /**
     * Picks fuel for {@code ticksNeeded}: with an explicit matcher only that item, otherwise the cheap list in
     * priority order. The main hand is never touched. The caller removes the returned stacks from the inventory.
     */
    public static FuelPick pick(
            CompanionEntity companion,
            ServerLevel level,
            BlockPos furnacePos,
            int ticksNeeded,
            @Nullable ItemMatcher explicit) {
        return pick(companion, level, furnacePos, ticksNeeded, explicit, List.of());
    }

    /**
     * The same pick, never using stock the caller has already committed to something else. {@code reserved} holds the
     * exact stacks the job intends to load as input; a log or a plank can be both food to cook with and a cheap fuel,
     * so letting fuel spend them would debit one batch and load it into both the input and the fuel slot.
     */
    public static FuelPick pick(
            CompanionEntity companion,
            ServerLevel level,
            BlockPos furnacePos,
            int ticksNeeded,
            @Nullable ItemMatcher explicit,
            List<ItemStack> reserved) {
        if (explicit != null) {
            return take(companion, level, furnacePos, explicit, Math.max(0, ticksNeeded), reserved);
        }
        for (Supplier<Optional<ItemMatcher>> candidate : CHEAP) {
            Optional<ItemMatcher> matcher = candidate.get();
            if (matcher.isEmpty()) {
                continue;
            }
            FuelPick pick = take(companion, level, furnacePos, matcher.get(), Math.max(0, ticksNeeded), reserved);
            if (!pick.stacks().isEmpty()) {
                return pick;
            }
        }
        return FuelPick.empty();
    }

    private static FuelPick take(
            CompanionEntity companion,
            ServerLevel level,
            BlockPos furnacePos,
            ItemMatcher matcher,
            int ticksNeeded,
            List<ItemStack> reserved) {
        SimpleContainer inventory = companion.inventory();
        // Count per inventory slot how much of it the input already claims, so a mixed slot only spends its surplus.
        int[] claimed = new int[inventory.getContainerSize()];
        for (ItemStack stack : reserved) {
            if (stack == null || stack.isEmpty()) continue;
            int left = stack.getCount();
            for (int slot = 0; slot < inventory.getContainerSize() && left > 0; slot++) {
                ItemStack held = inventory.getItem(slot);
                if (held.isEmpty() || !ItemStack.isSameItemSameComponents(held, stack)) continue;
                int take = Math.min(left, held.getCount() - claimed[slot]);
                claimed[slot] += take;
                left -= take;
            }
        }
        ItemStack prototype = null;
        List<ItemStack> picked = new ArrayList<>();
        int covered = 0;
        for (int slot = 0; slot < inventory.getContainerSize() && covered < ticksNeeded; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !matcher.test(stack)) {
                continue;
            }
            if (prototype == null) {
                prototype = stack.copyWithCount(1);
            } else if (!ItemStack.isSameItemSameComponents(prototype, stack)) {
                // A furnace fuel slot holds one item type; mixing would make the extra stacks unusable.
                continue;
            }
            int perItem = burnTicks(level, furnacePos, stack);
            if (perItem <= 0) {
                continue;
            }
            int available = stack.getCount() - claimed[slot];
            if (available <= 0) {
                continue;
            }
            int missing = ticksNeeded - covered;
            int count = Math.min(available, (missing + perItem - 1) / perItem);
            if (count <= 0) {
                continue;
            }
            picked.add(stack.copyWithCount(count));
            covered += count * perItem;
        }
        return new FuelPick(picked, covered);
    }
}
