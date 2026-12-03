package dev.friendai.features.survival.minecraft.task;

import dev.friendai.entity.CompanionCarryData;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.survival.DeathRecord;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Walks back to where the companion died and collects what it dropped there.
 *
 * <p>The trip has two phases on purpose: a journey to the death site on the normal navigator, then one bounded local
 * collection round, because a round that had to walk ninety blocks would spend its whole budget on the road. The drops
 * are recorded with the item entities they spawned, so the collector takes those and nothing else, and a spot that
 * turned into lava or fire is refused instead of walked into. The record is cleared only when the site is resolved —
 * collected, or provably gone — or when the trip is explicitly abandoned; a partial round keeps it so a later attempt
 * can finish the job.
 */
public final class RecoverDropsTask implements Task {
    public static final String TYPE = "recover_drops";
    /** How far around the death spot a drop may lie; the death itself can throw a stack a few blocks. */
    private static final int COLLECT_RADIUS = 16;
    /**
     * How close to the site the body counts as already arrived. The site cell itself is the one cell no stance can
     * approach (the body occupies it), so a respawn on the death spot must start the round where it stands.
     */
    private static final double SITE_REACHED = 2.0;
    /** How far the collector is asked to look; the death itself can throw a stack a few blocks. */
    private static final int MAX_REACH = 96;
    /**
     * Older than this and the items are gone: vanilla removes an item entity after {@code ItemEntity.LIFETIME}
     * (6000 ticks), so a trip is promised only inside the margin.
     */
    private static final long DEADLINE_TICKS = 5_400;
    /** A round that moves nothing for this long is reported instead of retried until the deadline. */
    private static final long STALLED_TICKS = 200;
    /** A collector that never saw one of our drops stops after this long instead of scanning forever. */
    private static final long EMPTY_SEARCH_TICKS = 100;
    /** Below this health or food the trip is abandoned rather than risked. */
    private static final int MIN_HEALTH = 6;

    private static final int MIN_FOOD = 6;

    /** Finds the attributed death record that could supply a delivery before replacement gathering. */
    public static Optional<RecoverDropsTask> forDelivery(TaskContext c, ItemMatcher matcher, long attemptedDeathTick) {
        UUID owner = c.companion().ownerUuid();
        if (owner == null) return Optional.empty();
        var store = CompanionCarryData.get(c.level().getServer());
        if (store.refusedRecovery(owner)) return Optional.empty();
        return store.openDrops(owner)
                .filter(death ->
                        death.tick() != attemptedDeathTick && !death.drops().unrecoverable() && !tooLate(c, death))
                .filter(death -> death.dimension()
                        .equals(c.level().dimension().identifier().getPath()))
                .filter(death ->
                        c.companion().distanceToSqr(Vec3.atCenterOf(new BlockPos(death.x(), death.y(), death.z())))
                                <= MAX_REACH * MAX_REACH)
                .filter(death -> death.drops().entities().stream()
                        .anyMatch(
                                id -> c.level().getEntity(id) instanceof net.minecraft.world.entity.item.ItemEntity drop
                                        && matcher.test(drop.getItem())))
                .map(death -> new RecoverDropsTask(death.tick()));
    }

    /** Restarts a delivery trip from the live body and the same death record; collected stacks stay collected. */
    public static Optional<Task> restoreDelivery(TaskState state, TaskContext context) {
        try {
            long tick = Long.parseLong(state.data());
            return tick < 0 ? Optional.empty() : Optional.of(new RecoverDropsTask(tick));
        } catch (NumberFormatException invalidTick) {
            return Optional.empty();
        }
    }

    public RecoverDropsTask() {
        this(-1);
    }

    private RecoverDropsTask(long deliveryDeathTick) {
        this.deliveryDeathTick = deliveryDeathTick;
    }

    public long deliveryDeathTick() {
        return deliveryDeathTick;
    }

    @Override
    public @Nullable String saveData() {
        return deliveryDeathTick < 0 ? null : Long.toString(deliveryDeathTick);
    }

    private final long deliveryDeathTick;
    private @Nullable BlockPos target;
    private @Nullable UUID owner;
    private Set<UUID> recorded = Set.of();
    private int expectedStacks;
    private @Nullable DropCollector collector;
    private @Nullable Approach journey;
    private boolean arrived;
    private boolean failed;
    private long startedAt;
    private long lastProgressAt;
    private int lastCollected;
    private String summary = "no drops to recover";

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void start(TaskContext c) {
        CompanionEntity companion = c.companion();
        owner = companion.ownerUuid();
        if (owner == null) {
            fail("You (the companion) have no owner to recover things for");
            return;
        }
        CompanionCarryData store = CompanionCarryData.get(c.level().getServer());
        if (store.refusedRecovery(owner)) {
            abandon(c, "your owner told you to leave your dropped items");
            return;
        }
        Optional<DeathRecord> open =
                store.openDrops(owner).filter(death -> deliveryDeathTick < 0 || deliveryDeathTick == death.tick());
        if (open.isEmpty()) {
            fail("You (the companion) left nothing behind");
            return;
        }
        DeathRecord death = open.get();
        if (!death.dimension().equals(c.level().dimension().identifier().getPath())) {
            abandon(c, "your things are still in " + death.dimension() + ", and you are not there");
            return;
        }
        if (death.drops().unrecoverable()) {
            abandon(c, "your things burnt or fell where you cannot reach them");
            return;
        }
        if (tooLate(c, death)) {
            abandon(c, "your things are long gone by now");
            return;
        }
        if (companion.getHealth() < MIN_HEALTH || c.foodLevel() < MIN_FOOD) {
            fail("You (the companion) are too hurt or too hungry for that trip");
            return;
        }
        target = new BlockPos(death.x(), death.y(), death.z());
        recorded = Set.copyOf(death.drops().entities());
        expectedStacks = Math.max(death.drops().stacks().size(), recorded.size());
        if (hazard(c, target)) {
            target = null;
            abandon(c, "the place where you died is on fire or full of lava");
            return;
        }
        double away = companion.position().distanceTo(Vec3.atCenterOf(target));
        if (away > MAX_REACH) {
            abandon(c, "where you died is too far to walk from here");
            return;
        }
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) {
            return TaskStatus.FAILED;
        }
        if (target == null || owner == null) {
            summary = "no drops to recover";
            return TaskStatus.SUCCESS;
        }
        if (!arrived && journey == null && alreadyThere(c)) {
            // A body that came back within the round's own radius needs no walk, and the site cell itself has no
            // stance to approach: a respawn on the death spot would otherwise report that it cannot get back.
            arrived = true;
        }
        if (!arrived) {
            if (journey == null) journey = new Approach(target);
            switch (journey.tick(c)) {
                case UNREACHABLE -> {
                    abandon(c, "You (the companion) can't find a way back to where you died");
                    return TaskStatus.FAILED;
                }
                case MOVING -> {
                    return TaskStatus.RUNNING;
                }
                case IN_REACH -> arrived = true;
            }
        }
        if (collector == null) {
            // The journey did the walking; the round only collects what lies around the site.
            collector = new DropCollector(Vec3.atCenterOf(target), COLLECT_RADIUS, null, recorded);
            startedAt = c.level().getGameTime();
            lastProgressAt = startedAt;
            lastCollected = 0;
        }
        DropCollector.State state = collector.tick(c);
        if (collector.collected() != lastCollected) {
            lastCollected = collector.collected();
            lastProgressAt = c.level().getGameTime();
        }
        if (state == DropCollector.State.COLLECTING) {
            // Nothing of ours lies there any more (the owner took it, it burnt, it despawned): stop looking.
            if (!collector.sawIntended() && c.level().getGameTime() - startedAt > EMPTY_SEARCH_TICKS) {
                summary = "You (the companion) got back to the spot and your things were gone";
                finish(c);
                return TaskStatus.SUCCESS;
            }
            // A stalled round (no room in the bag, a drop behind a wall) reports what is left instead of looping, and
            // keeps the record: the site is not resolved, so a later attempt may still finish it.
            if (c.level().getGameTime() - lastProgressAt > STALLED_TICKS) {
                summary = "fetched " + collector.collectedStacks().size() + " of " + expectedStacks
                        + " stacks; the rest stay on the ground";
                failed = true;
                return TaskStatus.FAILED;
            }
            return TaskStatus.RUNNING;
        }
        int recovered = collector.collectedStacks().size();
        summary = "recovered " + recovered + " of " + expectedStacks + " stacks";
        if (!collector.leftovers().isEmpty()) {
            summary += ", " + collector.leftovers().size() + " left on the ground";
        }
        finish(c);
        return TaskStatus.SUCCESS;
    }

    @Override
    public void stop(TaskContext c) {
        if (journey != null) {
            journey.stop(c);
        }
        if (collector != null) {
            collector.stop(c);
        }
    }

    @Override
    public String describe() {
        return target == null
                ? "looking for what you dropped"
                : "fetching what you dropped at " + target.getX() + " " + target.getY() + " " + target.getZ();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    /** Whether the body stands on the site: the round takes what is at its feet, so there is nothing to walk to. */
    private boolean alreadyThere(TaskContext c) {
        return target != null && c.companion().position().distanceTo(Vec3.atCenterOf(target)) <= SITE_REACHED;
    }

    private void fail(String reason) {
        failed = true;
        summary = reason;
    }

    /** A terminal refusal: the record is dropped so the same hopeless trip is not planned again. */
    private void abandon(TaskContext c, String reason) {
        fail(reason);
        finish(c);
    }

    /** Ends the attempt for good: the record is cleared so a finished trip is not retried. */
    private void finish(TaskContext c) {
        if (owner != null) {
            var store = CompanionCarryData.get(c.level().getServer());
            if (deliveryDeathTick < 0
                    || store.openDrops(owner)
                            .filter(death -> deliveryDeathTick == death.tick())
                            .isPresent()) {
                store.clearDrops(owner);
            }
        }
    }

    private static boolean tooLate(TaskContext c, DeathRecord death) {
        return c.level().getGameTime() - death.tick() > DEADLINE_TICKS;
    }

    private static boolean hazard(TaskContext c, BlockPos pos) {
        return c.level().getFluidState(pos).is(FluidTags.LAVA)
                || c.level().getBlockState(pos).is(Blocks.FIRE)
                || c.level().getBlockState(pos).is(Blocks.LAVA);
    }

    /** Whether the record still has drops this task can look for. */
    public static boolean anythingToFetch(TaskContext c, UUID owner) {
        return CompanionCarryData.get(c.level().getServer())
                .openDrops(owner)
                .filter(death -> !death.drops().unrecoverable())
                .filter(death -> !death.dimension().isEmpty())
                .isPresent();
    }

    /** The recorded entity ids, for a caller that wants to know what the trip is about without starting it. */
    public static List<UUID> recordedEntities(TaskContext c, UUID owner) {
        return CompanionCarryData.get(c.level().getServer())
                .openDrops(owner)
                .map(death -> death.drops().entities())
                .orElse(List.of());
    }
}
