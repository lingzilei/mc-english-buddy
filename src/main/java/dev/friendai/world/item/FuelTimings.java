package dev.friendai.world.item;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CookingFuel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.providers.number.ints.ResolvableInt;
import net.minecraft.world.phys.Vec3;

/** Runtime cooking-fuel values shared by resource planning and furnace execution. */
public final class FuelTimings {
    /**
     * One item's burn time as the runtime reports it, by item id, for the planner's pure fuel budget. The table
     * depends on the loaded data, not on a position, so it is built once per recipe manager — the same key the
     * crafting index uses. A data component that cannot be resolved here is simply left out.
     */
    private static final Map<Object, Map<String, Integer>> BURN_TABLES = new WeakHashMap<>();

    private FuelTimings() {}

    /** How many ticks one item of each cooking fuel known to this level burns, bounded and cached per data set. */
    public static synchronized Map<String, Integer> burnTable(ServerLevel level, BlockPos pos) {
        if (level == null) {
            return Map.of();
        }
        Object key = level.recipeAccess();
        Map<String, Integer> cached = BURN_TABLES.get(key);
        if (cached != null) {
            return cached;
        }
        Map<String, Integer> table = new LinkedHashMap<>();
        for (Item item : BuiltInRegistries.ITEM) {
            ItemStack probe = new ItemStack(item);
            if (!probe.has(DataComponents.COOKING_FUEL)) {
                continue;
            }
            int ticks = burnTicks(level, pos, probe);
            if (ticks > 0) {
                table.put(BuiltInRegistries.ITEM.getKey(item).toString(), ticks);
            }
        }
        Map<String, Integer> frozen = Map.copyOf(table);
        BURN_TABLES.put(key, frozen);
        return frozen;
    }

    public static boolean isFuel(ItemStack stack) {
        return !stack.isEmpty() && stack.has(DataComponents.COOKING_FUEL);
    }
    /** How many ticks one item of this stack burns; 0 when it is not a fuel. */
    public static int burnTicks(ServerLevel level, BlockPos furnacePos, ItemStack stack) {
        if (stack.isEmpty()) {
            return 0;
        }
        return ResolvableInt.getFromItem(
                stack, DataComponents.COOKING_FUEL, CookingFuel::burnTime, lootContext(level, furnacePos), 0);
    }

    /**
     * The context vanilla builds for a block entity at this position; a missing block entity uses the plain
     * block context, which is enough for every vanilla fuel.
     */
    private static LootContext lootContext(ServerLevel level, BlockPos pos) {
        LootParams.Builder params = new LootParams.Builder(level)
                .withParameter(LootContextParams.BLOCK_STATE, level.getBlockState(pos))
                .withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(pos));
        BlockEntity entity = level.getBlockEntity(pos);
        if (entity instanceof Container container) {
            params.withParameter(LootContextParams.BLOCK_ENTITY, entity)
                    .withParameter(LootContextParams.CONTAINER, container);
            return new LootContext.Builder(params.create(LootContextParamSets.CONTAINER_PROCESS))
                    .create(Optional.empty());
        }
        return new LootContext.Builder(params.withParameter(LootContextParams.TOOL, ItemStack.EMPTY)
                        .create(LootContextParamSets.BLOCK))
                .create(Optional.empty());
    }
}
