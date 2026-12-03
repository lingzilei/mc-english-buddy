package dev.friendai.world.block;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.TaskContext;
import dev.friendai.task.interact.PlaceSpot;
import dev.friendai.task.inventory.CreativeItemLease;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Temporary dirt or cobblestone blocks that let the companion build where a standing player could not: one block as a
 * support under a block with nothing to attach to, and a pillar the companion climbs by placing a block at its feet,
 * stepping onto it and repeating.
 *
 * <p>Everything here comes from the companion's own inventory, is recorded in {@link #placed()}, and is removed again
 * top-down. Only a recorded position that still holds dirt or cobblestone is ever broken. Only the surplus the
 * blueprint does not need may be spent: the scaffold never takes the material of a wall or a foundation.
 */
public final class Scaffold {
    public enum State {
        CLIMBING,
        READY,
        FAILED
    }
    /** The failure text when the companion carries nothing left to scaffold with. */
    public static final String OUT_OF_MATERIAL = "You (the companion) ran out of dirt or cobblestone for scaffolding";
    /** The failure text when the bag holds the material but the planned work still needs it. */
    public static final String RESERVED_ONLY_PREFIX = "only ";
    /** How many blocks one pillar may climb above where it started. */
    public static final int MAX_PILLAR = 16;

    private enum Pillar {
        IDLE,
        JUMPING,
        PLACING
    }

    private static final int JUMP_TIMEOUT = 40;
    private static final double CENTER_TOLERANCE = 0.1;
    private Pillar pillarPhase = Pillar.IDLE;
    private BlockPos pillarFeet;
    private int pillarTicks;
    private final CompanionEntity companion;
    private final List<BlockPos> placed = new ArrayList<>();
    private Map<Item, Integer> reserved = Map.of();
    private String failure = "";
    private boolean climbing;
    private int climbX;
    private int climbZ;
    private int climbBaseY;
    private List<BlockPos> removal;
    private int removalIndex;
    private BlockBreaker breaker;
    /** The block being taken out from under the feet, one step at a time. */
    private BlockBreaker descentBreaker;

    public Scaffold(CompanionEntity companion) {
        this.companion = companion;
    }
    /** Keeps {@code needed} items for the blueprint: only what is left over may be spent on scaffolding. */
    public void reserve(Map<Item, Integer> needed) {
        this.reserved = Map.copyOf(needed);
    }
    /**
     * One item of the reserve was placed in the blueprint, so the blueprint needs that much less. Without this the
     * reserve would keep counting material the build has already spent, and the scaffold would starve itself after
     * the foundation.
     */
    public void spend(Item item) {
        int left = reserved.getOrDefault(item, 0);
        if (left <= 0) {
            return;
        }
        Map<Item, Integer> remaining = new HashMap<>(reserved);
        if (left == 1) {
            remaining.remove(item);
        } else {
            remaining.put(item, left - 1);
        }
        reserved = Map.copyOf(remaining);
    }

    /**
     * Whether the companion carries dirt or cobblestone the blueprint does not need. Without a surplus a tall build
     * must be refused up front instead of spending its own wall or foundation material on a pillar.
     */
    public boolean canScaffold() {
        return surplus(Items.DIRT) > 0 || surplus(Items.COBBLESTONE) > 0;
    }

    public boolean canScaffold(TaskContext context) {
        return canScaffold() || context.creativeMaterials();
    }

    /**
     * How many more scaffold blocks the companion can spend: the surplus dirt plus the surplus cobblestone, or an
     * effectively unlimited number when the run may use creative materials. A task that only checks
     * {@link #canScaffold()} starts a ten-block climb with one block in the bag and fails halfway.
     */
    public int available(TaskContext context) {
        if (context.creativeMaterials()) {
            return Integer.MAX_VALUE / 4;
        }
        return surplus(Items.DIRT) + surplus(Items.COBBLESTONE);
    }

    /** The blocks this scaffold placed and that are expected to be removed again. */
    public List<BlockPos> placed() {
        return List.copyOf(placed);
    }

    /**
     * Takes over scaffold blocks that are already in the world, from a build that was saved and reloaded. Nothing is
     * placed and no material is spent: the blocks are only recorded so {@link #removeAll()} removes them at the end.
     * A recorded position that no longer holds dirt or cobblestone is skipped there.
     */
    public void adopt(List<BlockPos> positions) {
        for (BlockPos pos : positions) {
            remember(pos);
        }
    }

    /** How many blocks the scaffold placed in total. */
    public int used() {
        return placed.size();
    }

    /** Why the last {@link #support} or {@link #pillarTo} failed. */
    public String failure() {
        return failure;
    }

    /** Whether the last failure was a lack of dirt or cobblestone. */
    public boolean outOfMaterial() {
        return OUT_OF_MATERIAL.equals(failure);
    }

    /** Whether the last failure was material the planned work still needs, which is not the same as having none. */
    public boolean reservedOnly() {
        return failure != null && failure.startsWith(RESERVED_ONLY_PREFIX);
    }

    /**
     * Why no block can be spent: the reserve, named with what the bag actually holds, or the plain lack of material.
     * The wording tells the model which remedy is open to it — mine more, gather dirt, or replan — without the mod
     * choosing one.
     */
    private String materialFailure() {
        int cobble = count(companion, Items.COBBLESTONE);
        if (cobble > 0 && surplus(Items.COBBLESTONE) <= 0) {
            return RESERVED_ONLY_PREFIX + cobble + " minecraft:cobblestone left, and the plan still needs it";
        }
        int dirt = count(companion, Items.DIRT);
        if (dirt > 0 && surplus(Items.DIRT) <= 0) {
            return RESERVED_ONLY_PREFIX + dirt + " minecraft:dirt left, and the plan still needs it";
        }
        return OUT_OF_MATERIAL;
    }

    /**
     * Places one scaffold block at {@code below} so the block above it has a support face. Returns false when no
     * support can be placed there (no sturdy neighbour, the cell is not free, or no material).
     */
    public boolean support(BlockPos below) {
        return support(new TaskContext(companion, level()), below);
    }

    public boolean support(TaskContext context, BlockPos below) {
        return support(context, below, below.above());
    }

    /**
     * Places one scaffold block at {@code cell} to give {@code target} a face to click, wherever the target stands
     * beside it. Returns false when the support cannot be placed there (no sturdy neighbour, the cell is not free,
     * the target is no longer free, or no material).
     */
    public boolean support(TaskContext context, BlockPos cell, BlockPos target) {
        failure = "";
        ServerLevel level = level();
        BlockState there = level.getBlockState(cell);
        if (isScaffold(there)) {
            return true;
        }
        if (cell.getY() < level.getMinY()
                || !there.canBeReplaced()
                || !there.getFluidState().isEmpty()) {
            return false;
        }
        if (!level.getBlockState(target).canBeReplaced()) {
            return false;
        }
        if (companion.getBoundingBox().intersects(new AABB(cell))) {
            return false;
        }
        Optional<PlaceSpot.Spot> spot = PlaceSpot.spotAt(level, cell);
        if (spot.isEmpty()) {
            return false;
        }
        CreativeItemLease lease = takeMaterial(context);
        if (lease == null) {
            failure = materialFailure();
            return false;
        }
        lease.place(companion.hands(), spot.get().against(), spot.get().face());
        if (!isScaffold(level.getBlockState(cell))) {
            failure = "can't place a scaffold block at " + coords(cell);
            return false;
        }
        remember(cell);
        return true;
    }

    /**
     * Climbs the companion's own column until its feet reach {@code y}: each step jumps and places a scaffold
     * block at the old feet once the companion has risen above it. Returns {@link State#CLIMBING} while more steps
     * are needed, {@link State#READY} once the feet are at or above {@code y}, and {@link State#FAILED} when the
     * column is blocked, a block has no support face or the inventory has no scaffolding left.
     */
    public State pillarTo(int y) {
        return pillarTo(new TaskContext(companion, level()), y, MAX_PILLAR);
    }

    public State pillarTo(TaskContext context, int y) {
        return pillarTo(context, y, MAX_PILLAR);
    }

    /**
     * Climbs to {@code y} with at most {@code maxPillar} blocks above where the climb started. The tree skill passes
     * its own cap: a tall tree is the one case where more than {@link #MAX_PILLAR} is worth the material.
     */
    public State pillarTo(TaskContext context, int y, int maxPillar) {
        failure = "";
        ServerLevel level = level();
        if (pillarPhase == Pillar.JUMPING) {
            holdColumn();
            if (++pillarTicks > JUMP_TIMEOUT) {
                resetPillar();
                failure = "couldn't jump onto the scaffold block";
                return State.FAILED;
            }
            if (companion.getY() >= pillarFeet.getY() + 1.0) {
                pillarPhase = Pillar.PLACING;
            } else if (companion.onGround()) {
                companion.getJumpControl().jump();
            }
            return State.CLIMBING;
        }
        if (pillarPhase == Pillar.PLACING) {
            holdColumn();
            if (!companion.placement().ready()) {
                // Stay in the placing phase: the countdown ends and the block goes in under the feet.
                return State.CLIMBING;
            }
            Optional<PlaceSpot.Spot> spot = PlaceSpot.spotAt(level, pillarFeet);
            if (spot.isEmpty()) {
                failure = "can't place a scaffold block at " + coords(pillarFeet);
                resetPillar();
                return State.FAILED;
            }
            CreativeItemLease lease = takeMaterial(context);
            if (lease == null) {
                failure = materialFailure();
                resetPillar();
                return State.FAILED;
            }
            lease.place(companion.hands(), spot.get().against(), spot.get().face());
            if (!isScaffold(level.getBlockState(pillarFeet))) {
                // CompanionHands returns the unconsumed item even when placement fails.
                failure = "can't place a scaffold block at " + coords(pillarFeet);
                resetPillar();
                return State.FAILED;
            }
            remember(pillarFeet);
            resetPillar();
            return companion.blockPosition().getY() >= y ? State.READY : State.CLIMBING;
        }
        // A path can hand off while the companion is still descending from a step.
        // Use the landing cell as the base so the next jump only has to clear one block.
        if (!companion.onGround()) {
            if (pillarTicks == 0 && companion.blockPosition().getY() < y && !canScaffold(context)) {
                failure = materialFailure();
                return State.FAILED;
            }
            if (++pillarTicks <= JUMP_TIMEOUT) return State.CLIMBING;
            resetPillar();
            failure = "couldn't land before starting the scaffold climb";
            return State.FAILED;
        }
        BlockPos feet = companion.blockPosition();
        if (feet.getY() >= y) {
            pillarTicks = 0;
            climbing = false;
            return State.READY;
        }
        // The body can stand on the edge of a block while its centre is already in the next cell.
        BlockPos overSupport = companion.getOnPos().above();
        if (overSupport.getY() == feet.getY()) {
            feet = overSupport;
        }
        if (!climbing || feet.getX() != climbX || feet.getZ() != climbZ || feet.getY() < climbBaseY) {
            climbing = true;
            climbX = feet.getX();
            climbZ = feet.getZ();
            climbBaseY = feet.getY();
        }
        if (y - climbBaseY > maxPillar) {
            failure = "a scaffold taller than " + maxPillar + " blocks isn't possible";
            return State.FAILED;
        }
        BlockPos up = feet.above();
        if (!level.getBlockState(up).canBeReplaced()
                || !level.getBlockState(up.above()).canBeReplaced()) {
            failure = "can't scaffold up through " + coords(up);
            return State.FAILED;
        }
        if (PlaceSpot.spotAt(level, feet).isEmpty()) {
            failure = "can't place a scaffold block at " + coords(feet) + ": nothing to place it against";
            return State.FAILED;
        }
        if (!canScaffold(context)) {
            failure = materialFailure();
            return State.FAILED;
        }
        double centerX = feet.getX() + 0.5;
        double centerZ = feet.getZ() + 0.5;
        companion.getNavigation().stop();
        if (Math.abs(companion.getX() - centerX) > CENTER_TOLERANCE
                || Math.abs(companion.getZ() - centerZ) > CENTER_TOLERANCE) {
            if (++pillarTicks > JUMP_TIMEOUT) {
                resetPillar();
                failure = "couldn't center over the scaffold support";
                return State.FAILED;
            }
            companion.getMoveControl().setWantedPosition(centerX, companion.getY(), centerZ, 0.5);
            return State.CLIMBING;
        }
        holdColumn();
        pillarFeet = feet;
        pillarTicks = 0;
        pillarPhase = Pillar.JUMPING;
        companion.getJumpControl().jump();
        return State.CLIMBING;
    }

    /** A scaffold jump travels straight up, even after walking or sprinting into the column. */
    private void holdColumn() {
        companion.getMoveControl().setWait();
        companion.setZza(0.0f);
        companion.setXxa(0.0f);
        companion.setDeltaMovement(0.0, companion.getDeltaMovement().y, 0.0);
    }

    /**
     * Descends by taking the recorded column apart under its feet: the block under the feet is broken, the companion
     * falls a single block onto the next, and the loop repeats until the feet reach {@code feetY} or the block below
     * is no longer this scaffold's. It never breaks the last support into a longer fall; a missing landing is a
     * failure, not a drop.
     */
    public State descendTo(TaskContext context, int feetY) {
        return descend(context, feetY);
    }

    /** Takes the whole remaining column down under the feet, however far the ground is. */
    public State takeDown(TaskContext context) {
        return descend(context, Integer.MIN_VALUE);
    }

    private State descend(TaskContext context, int feetY) {
        failure = "";
        ServerLevel level = level();
        if (descentBreaker != null) {
            switch (descentBreaker.tick(context)) {
                case WORKING -> {
                    return State.CLIMBING;
                }
                case BROKEN, GONE -> {
                    descentBreaker = null;
                    return State.CLIMBING;
                }
                case UNREACHABLE -> {
                    descentBreaker = null;
                    failure = "couldn't reach the scaffold under your feet";
                    return State.FAILED;
                }
                case PROTECTED -> {
                    failure = descentBreaker.reason(BlockBreaker.State.PROTECTED);
                    descentBreaker = null;
                    return State.FAILED;
                }
                case OUT_OF_SIGHT -> {
                    descentBreaker = null;
                    return State.CLIMBING;
                }
            }
        }
        if (companion.blockPosition().getY() <= feetY) {
            return State.READY;
        }
        if (!companion.onGround()) {
            return State.CLIMBING;
        }
        BlockPos support = companion.blockPosition().below();
        if (!stillScaffold(level, support)) {
            return State.READY;
        }
        BlockPos landing = support.below();
        boolean grounded = level.hasChunkAt(landing)
                && (!level.getBlockState(landing)
                                .getCollisionShape(level, landing)
                                .isEmpty()
                        || stillScaffold(level, landing));
        if (!grounded) {
            failure = "there is nothing to land on under the scaffold at " + coords(support);
            return State.FAILED;
        }
        descentBreaker = new BlockBreaker(support, state -> stillScaffold(level, support), false, true);
        return State.CLIMBING;
    }

    private boolean stillScaffold(ServerLevel level, BlockPos pos) {
        return placed.contains(pos) && level.hasChunkAt(pos) && isScaffold(level.getBlockState(pos));
    }

    /** Whether the companion currently stands on a scaffold block this scaffold placed and still owns. */
    public boolean standingOnScaffold() {
        return stillScaffold(level(), companion.blockPosition().below());
    }

    private void resetPillar() {
        pillarPhase = Pillar.IDLE;
        pillarFeet = null;
        pillarTicks = 0;
    }

    /**
     * Breaks every block this scaffold placed, highest first. The block breaker walks within reach of each block.
     * Returns
     * {@link State#CLIMBING} while a block is being broken, {@link State#READY} when none is left, and
     * {@link State#FAILED} after attempting all supports if any cannot be removed. Blocks that no longer hold
     * the scaffold material are skipped.
     */
    public State removeAll() {
        ServerLevel level = level();
        if (removal == null) {
            failure = "";
            removal = new ArrayList<>(placed);
            removal.sort(Comparator.comparingInt((BlockPos pos) -> pos.getY()).reversed());
            removalIndex = 0;
        }
        while (removalIndex < removal.size()) {
            if (breaker != null) {
                // The block is already gone while the drops are being collected; the state check below must wait
                // until the breaker is done, or the position would be skipped twice.
                switch (breaker.tick(new TaskContext(companion, level))) {
                    case WORKING -> {
                        return State.CLIMBING;
                    }
                    case BROKEN, GONE -> {
                        breaker = null;
                        removalIndex++;
                    }
                    case UNREACHABLE -> {
                        return skipBlockedSupport("couldn't reach scaffold at " + coords(removal.get(removalIndex)));
                    }
                    case PROTECTED -> {
                        String why = breaker.reason(BlockBreaker.State.PROTECTED);
                        BlockPos blocked = removal.get(removalIndex);
                        if (!companion.hands().canInteract(blocked)
                                || level.getBlockState(blocked).getDestroySpeed(level, blocked) < 0) {
                            return skipBlockedSupport(why);
                        }
                        return skipBlockedSupport("scaffold breaker was blocked at " + coords(blocked));
                    }
                    case OUT_OF_SIGHT -> {
                        return skipBlockedSupport("scaffold is out of sight at " + coords(removal.get(removalIndex)));
                    }
                }
                continue;
            }
            BlockPos pos = removal.get(removalIndex);
            if (!isScaffold(level.getBlockState(pos))) {
                removalIndex++;
                continue;
            }
            // Taking down its own scaffold: the structure it helped build may hide the block, and leaving it behind
            // is worse, so this breaker does not require line of sight.
            breaker = new BlockBreaker(pos, Scaffold::isScaffold, false, true);
        }
        return failure.isEmpty() ? State.READY : State.FAILED;
    }

    private State skipBlockedSupport(String reason) {
        if (failure.isEmpty()) {
            failure = reason;
        }
        breaker = null;
        removalIndex++;
        return State.CLIMBING;
    }

    /** How many of the placed blocks still hold the scaffold material. */
    public int left() {
        ServerLevel level = level();
        int left = 0;
        for (BlockPos pos : placed) {
            if (isScaffold(level.getBlockState(pos))) {
                left++;
            }
        }
        return left;
    }

    /** Stops navigation and the break in progress. Never writes to the world. */
    public void stop() {
        if (breaker != null) {
            breaker.stop(new TaskContext(companion, level()));
            breaker = null;
        }
        if (descentBreaker != null) {
            descentBreaker.stop(new TaskContext(companion, level()));
            descentBreaker = null;
        }
        climbing = false;
        resetPillar();
    }

    /** Dirt, or cobblestone when that is the one the foundation will not use; only the surplus is considered. */
    private Item preferred() {
        int dirt = surplus(Items.DIRT);
        int cobble = surplus(Items.COBBLESTONE);
        if (dirt <= 0) {
            return cobble > 0 ? Items.COBBLESTONE : null;
        }
        if (cobble <= 0) {
            return Items.DIRT;
        }
        // Site prefers dirt for the foundation when there is more of it, so the scaffold takes the other one.
        return dirt > cobble ? Items.COBBLESTONE : Items.DIRT;
    }

    /** How much of {@code item} is carried beyond what the blueprint needs. */
    private int surplus(Item item) {
        // The blueprint's own need and the plan's need are both honoured: whichever is larger is off limits.
        int plan = companion.materialReserve().isEmpty()
                ? 0
                : companion
                        .materialReserve()
                        .reserved(BuiltInRegistries.ITEM.getKey(item).toString());
        return count(companion, item) - Math.max(reserved.getOrDefault(item, 0), plan);
    }

    private CreativeItemLease takeMaterial(TaskContext context) {
        Item item = preferred();
        boolean free = context.creativeMaterials();
        if (item == null && free) {
            item = Items.DIRT;
        }
        if (item == null) {
            return null;
        }
        ItemMatcher matcher = ItemMatcher.parse(
                        BuiltInRegistries.ITEM.getKey(item).toString())
                .orElse(null);
        if (matcher == null) {
            return null;
        }
        List<ItemStack> removed = InventoryOps.remove(companion.inventory(), matcher, 1);
        if (!removed.isEmpty()) {
            return CreativeItemLease.carried(removed.get(0));
        }
        return free ? CreativeItemLease.synthetic(new ItemStack(item)) : null;
    }

    private void remember(BlockPos pos) {
        if (!placed.contains(pos)) {
            placed.add(pos);
        }
    }

    private ServerLevel level() {
        return (ServerLevel) companion.level();
    }

    private static boolean isScaffold(BlockState state) {
        return state.is(Blocks.DIRT) || state.is(Blocks.COBBLESTONE);
    }

    private static int count(CompanionEntity companion, Item item) {
        int total = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
