package dev.friendai.features.acquisition.minecraft.search;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.acquisition.WorldFacts;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.features.farming.minecraft.Crops;
import dev.friendai.features.knowledge.ContainerFreshness;
import dev.friendai.features.knowledge.ResourceKnowledge;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.task.TaskContext;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.world.item.FuelTimings;
import dev.friendai.world.targeting.Threats;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** A bounded snapshot of directly observed surroundings for the obtain planner. */
public final class WorldScan {
    public static final int BLOCK_RADIUS = 64;
    public static final int BLOCK_VERTICAL = 16;
    public static final int MOB_RADIUS = 24;
    public static final int CONTAINER_RADIUS = 16;
    public static final int CROP_RADIUS = 16;

    private WorldScan() {}

    /**
     * How many blocks each carried tool can still break, by item id, so the planner can tell a worn tool from an
     * unused one without reading the world again. Only damageable stacks count; a stack on its last use counts as one
     * block and an unbreakable item is left out, which the planner reads as "no limit known".
     */
    private static Map<String, Integer> carriedToolBlocks(CompanionEntity companion) {
        Map<String, Integer> blocks = new LinkedHashMap<>();
        addToolBlocks(blocks, companion.getMainHandItem());
        addToolBlocks(blocks, companion.getOffhandItem());
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            addToolBlocks(blocks, companion.inventory().getItem(slot));
        }
        return blocks;
    }

    private static void addToolBlocks(Map<String, Integer> blocks, net.minecraft.world.item.ItemStack stack) {
        if (stack.isEmpty() || !stack.isDamageableItem()) {
            return;
        }
        int left = stack.getMaxDamage() - stack.getDamageValue();
        if (left <= 0) {
            return;
        }
        blocks.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), left, Integer::sum);
    }

    public static WorldFacts scan(
            ServerLevel level, CompanionEntity companion, int radius, boolean containers, boolean explore) {
        return scan(level, companion, radius, containers, explore, Set.of(), Set.of());
    }

    public static WorldFacts scan(TaskContext context, int radius, boolean containers, boolean explore) {
        return scan(context, radius, containers, explore, Set.of(), Set.of());
    }

    public static WorldFacts scan(
            TaskContext context,
            int radius,
            boolean containers,
            boolean explore,
            Set<Long> verifiedSiteIds,
            Set<Long> excludedSiteIds) {
        ServerLevel level = context.level();
        CompanionEntity companion = context.companion();
        ResourceCandidates evidence = context.resources();
        Map<String, Integer> blocks = new LinkedHashMap<>();
        for (var observation : evidence.confirmedDirectSight(companion, radius))
            blocks.merge(observation.blockId(), 1, Integer::sum);
        Map<String, Integer> mobs = countVisibleMobs(level, companion, MOB_RADIUS);
        Map<String, Integer> crops = countVisibleCrops(level, companion, evidence);
        Map<String, Integer> containerItems = containers ? countKnownContainerItems(context) : Map.of();
        Set<String> stations = new LinkedHashSet<>();
        for (Station station : Stations.available(level, companion)) {
            if (station != Station.INVENTORY) stations.add(station.noun());
        }
        return new WorldFacts(
                        blocks,
                        mobs,
                        containerItems,
                        crops,
                        stations,
                        explore,
                        Level.OVERWORLD.equals(level.dimension()),
                        explore ? evidence.plannerCandidates(companion, 20) : java.util.List.of(),
                        verifiedSiteIds,
                        excludedSiteIds,
                        Map.of())
                .withShearableNearby(countShearable(level, companion, MOB_RADIUS))
                .withToolBlocks(carriedToolBlocks(companion))
                .withFuelBurnTicks(FuelTimings.burnTable(level, companion.blockPosition()));
    }

    public static WorldFacts scan(
            ServerLevel level,
            CompanionEntity companion,
            int radius,
            boolean containers,
            boolean explore,
            Set<Long> verifiedSiteIds,
            Set<Long> excludedSiteIds) {
        return scan(new TaskContext(companion, level), radius, containers, explore, verifiedSiteIds, excludedSiteIds);
    }

    private static Map<String, Integer> countKnownContainerItems(TaskContext context) {
        ServerLevel level = context.level();
        CompanionEntity companion = context.companion();
        if (companion.ownerUuid() == null) return Map.of();
        Map<String, Integer> counts = new LinkedHashMap<>();
        var book = context.ownerKnowledge();
        // What changed inside a container opened a few minutes ago is still seen; older records are a hint.
        ContainerAccess.refreshLive(level, companion, book);
        String dimension = level.dimension().identifier().toString();
        BlockPos origin = companion.blockPosition();
        long now = level.getServer().overworld().getGameTime();
        for (ResourceKnowledge.ContainerObservation observation : book.containerObservations()) {
            var location = observation.location();
            if (!dimension.equals(location.dimension())
                    || !ContainerFreshness.remembered(observation.observedTick(), now)) continue;
            var pos = location.pos();
            double dx = pos.x() - origin.getX();
            double dy = pos.y() - origin.getY();
            double dz = pos.z() - origin.getZ();
            if (dx * dx + dy * dy + dz * dz > (double) CONTAINER_RADIUS * CONTAINER_RADIUS) continue;
            observation.items().forEach((item, amount) -> counts.merge(item, amount, Integer::sum));
        }
        return counts;
    }

    private static Map<String, Integer> countVisibleMobs(ServerLevel level, CompanionEntity companion, int radius) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        BlockPos origin = companion.blockPosition();
        for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, new AABB(origin).inflate(radius))) {
            if (entity == companion || entity instanceof Player) continue;
            Vec3 eye = companion.getEyePosition();
            Vec3 target = entity.getBoundingBox().getCenter();
            if (eye.distanceToSqr(target) > (double) radius * radius) continue;
            if (level.clip(new ClipContext(eye, target, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, companion))
                            .getType()
                    != HitResult.Type.MISS) continue;
            counts.merge(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString(), 1, Integer::sum);
        }
        return counts;
    }

    /**
     * Shearable animals the companion can see or reach, keyed by {@code entity type|variant}: a sheep contributes its
     * wool colour, and a shorn or unreachable one contributes nothing. Without this the planner counted every nearby
     * sheep, so a black flock made white wool look obtainable.
     */
    private static Map<String, Integer> countShearable(ServerLevel level, CompanionEntity companion, int radius) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Animal animal : level.getEntitiesOfClass(
                Animal.class,
                new AABB(companion.blockPosition()).inflate(radius),
                animal -> animal.isAlive()
                        && !animal.isRemoved()
                        && animal instanceof net.minecraft.world.entity.Shearable
                        && !Threats.isProtected(animal, companion))) {
            if (!((net.minecraft.world.entity.Shearable) animal).readyForShearing()) {
                continue;
            }
            Vec3 eye = companion.getEyePosition();
            Vec3 target = animal.getBoundingBox().getCenter();
            if (eye.distanceToSqr(target) > (double) radius * radius) {
                continue;
            }
            if (level.clip(new ClipContext(eye, target, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, companion))
                            .getType()
                    != HitResult.Type.MISS) {
                continue;
            }
            String type = BuiltInRegistries.ENTITY_TYPE.getKey(animal.getType()).toString();
            String variant = animal instanceof net.minecraft.world.entity.animal.sheep.Sheep sheep
                    ? sheep.getColor().getName()
                    : "";
            counts.merge(type + "|" + variant, 1, Integer::sum);
        }
        return counts;
    }

    private static Map<String, Integer> countVisibleCrops(
            ServerLevel level, CompanionEntity companion, ResourceCandidates evidence) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (var observation : evidence.confirmedDirectSight(companion, CROP_RADIUS)) {
            var p = observation.location().pos();
            BlockPos pos = new BlockPos(p.x(), p.y(), p.z());
            if (Crops.harvestable(level, pos).isPresent()) counts.merge(observation.blockId(), 1, Integer::sum);
        }
        return counts;
    }
}
