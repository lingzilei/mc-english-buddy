package dev.friendai.features.mining.minecraft.task;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.WorkCell;
import dev.friendai.debug.WorkKind;
import dev.friendai.debug.WorkSet;
import dev.friendai.debug.WorkStatus;
import dev.friendai.features.mining.minecraft.mining.SoftCover;
import dev.friendai.features.mining.minecraft.mining.TreeFinder;
import dev.friendai.features.mining.tree.CanopyRescue;
import dev.friendai.features.mining.tree.FellPlan;
import dev.friendai.features.mining.tree.FellPlanner;
import dev.friendai.features.mining.tree.TreeCandidateRanker;
import dev.friendai.features.mining.tree.TreeCell;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BlockBreaker;
import dev.friendai.world.block.BlockMatcher;
import dev.friendai.world.block.MiningRefusal;
import dev.friendai.world.block.Scaffold;
import dev.friendai.world.block.ScaffoldCleanupTask;
import dev.friendai.world.movement.Approach;
import dev.friendai.world.movement.LevelCellView;
import dev.friendai.world.movement.MoveHelper;
import dev.friendai.world.movement.Sight;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Fells one tree chosen when the task was made. A pure {@link FellPlanner} plan puts the companion beside the trunk
 * once, the climb is a single scaffold column, and trees reachable from one stance are cut from the base; taller trees are cut
 * crown first. Drops fall to the foot of the tree where the sweep looks. The task never pillars per log. A tree too tall for the climb cap, a tree with no clear side, an empty bag and a protected log are
 * refused with their own reason; a cancel leaves the column to {@link ScaffoldCleanupTask}.
 */
public final class FellTreeTask implements Task {
    /** How far from the foot of the tree the sweep after it looks for the drops. */
    private static final int SWEEP_RADIUS = 8;
    /** How close a drop must be to be taken without walking, while the job goes on. */
    private static final double FEET_RADIUS = 1.5;
    /** How many scaffold blocks one felling may climb; a vanilla tree stays far below. */
    static final int MAX_CLIMB = 32;
    /** How many times the companion tries to stand at the chosen column before another side is tried. */
    private static final int MAX_WALK_ATTEMPTS = 2;
    /** How many stranded drops one felling may rescue, and how many leaves it may break under one drop. */
    private static final int MAX_RESCUES = 8;

    private static final int MAX_LEAVES_PER_DROP = 3;
    /** How often the cut looks for a stranded drop, in ticks. */
    private static final int RESCUE_SCAN_TICKS = 10;
    /** How many unreachable log coordinates one report names before it counts the rest. */
    private static final int MAX_SHORTFALL_COORDS = 3;
    /** How many logs one frame may walk down through while looking for the log that hides the planned one. */
    private static final int MAX_BLOCKER_DEPTH = 32;
    /** How far below a leaf the rescue looks for the cell the item will land on. */
    private static final int MAX_LANDING_SCAN = 32;
    /** How long the end of the cut waits for the last drops to settle and be rescued, in ticks. */
    private static final int RESCUE_SETTLE_TICKS = 40;
    /**
     * How many collection rounds one felling may run. A round has a fixed tick budget; when the server is busy the
     * companion may not reach every drop in time, and a second round from the same foot finishes the job instead of
     * reporting a tree as done with its logs still on the ground.
     */
    private static final int MAX_SWEEP_ROUNDS = 4;

    /**
     * A route never digs a log. The trunk is cut by this task's own breaker, in order and recorded; a route that
     * tunnels through the tree destroys a log the felling never accounts for and cannot report.
     */
    private static final List<String> PROTECTED_ROUTE_BLOCKS = List.of("#minecraft:logs");

    private enum Phase {
        WALK,
        CLIMB,
        CUT,
        CLEANUP,
        SWEEP,
        DONE
    }

    private final TreeFinder.TreeInfo tree;
    private final BlockMatcher matcher;
    private final int limit;
    private final boolean collect;
    private final String label;
    /** The log item this felling produces, so only its own drops are recorded; set at start. */
    private ItemMatcher productMatcher;

    private final Set<BlockPos> remaining;
    /** Every log this task has ever counted, so a log found later is counted once. */
    private final Set<BlockPos> known;
    /** The logs this felling cut itself; a stage log that is already air and in here was cut out of order. */
    private final Set<BlockPos> taken = new HashSet<>();
    /** Logs that will not be cut, and why. */
    private final Map<BlockPos, String> blacklist = new LinkedHashMap<>();
    /** Logs that left the world or changed before they were reached: skipped, never counted as felled. */
    private final Map<BlockPos, String> skipped = new LinkedHashMap<>();
    /** Item entities this felling produced, so an owner's drop at the foot is never taken or rescued. */
    private final Set<UUID> producedDrops = new HashSet<>();
    /** Break cells whose vanilla drops may still spawn; each is scanned for a few ticks. */
    private final Map<BlockPos, Long> dropWindows = new LinkedHashMap<>();

    private static final long DROP_WINDOW_TICKS = 4;

    private int total;

    private FellPlan plan;
    private FellPlan.Climb climb;
    private List<FellPlan.Stage> stages = List.of();
    private int stageIndex;
    private int logIndex;
    private int candidateIndex;
    private int moveAttempts;
    private int cutCount;
    private Phase phase = Phase.WALK;

    private MoveHelper mover;
    private Scaffold scaffold;
    private BlockBreaker breaker;
    private boolean supportRetry;
    /** The log the current breaker is aimed at; it may be a log that hides the planned one, cut first. */
    private BlockPos breaking;

    private DropCollector sweep;
    /** The leaf being broken for a stranded drop, the drop it is for, and the drops given up on. */
    private BlockBreaker rescue;

    private UUID rescuing;
    private final Set<UUID> rescuedDrops = new HashSet<>();
    private final Map<UUID, Integer> rescueAttempts = new HashMap<>();
    private int rescueCount;
    private int sweepRounds;
    private long nextRescueScan;
    private int settleTicks;
    private int chunkWait;
    private TaskStatus pendingStatus;
    private BlockPos lastBroken;
    private long startTick;
    private String summary = "";
    private String refusal = "";
    private boolean finished;

    /**
     * @param limit how many logs to cut at most, crown first; 0 means the whole tree
     * @param collect whether to walk around picking the drops up afterwards; drops at the feet are always taken
     */
    public FellTreeTask(TreeFinder.TreeInfo tree, BlockMatcher matcher, int limit, boolean collect) {
        this.tree = tree;
        this.matcher = matcher;
        this.limit = limit;
        this.collect = collect;
        this.remaining = new LinkedHashSet<>(tree.logs());
        this.known = new HashSet<>(tree.logs());
        this.total = tree.logs().size();
        this.label = tree.type().endsWith("_log")
                ? tree.type().substring(0, tree.type().length() - 4)
                : tree.type();
    }

    @Override
    public String type() {
        return "fell_tree";
    }

    /** Resume constructor used only by the checkpoint decoder. */
    FellTreeTask(
            TreeFinder.TreeInfo tree,
            BlockMatcher matcher,
            int limit,
            boolean collect,
            int cutCount,
            Set<BlockPos> remaining,
            int total) {
        this(tree, matcher, limit, collect);
        this.remaining.clear();
        this.remaining.addAll(remaining);
        this.known.addAll(remaining);
        this.cutCount = cutCount;
        this.total = total;
    }

    BlockMatcher matcher() {
        return matcher;
    }

    TreeFinder.TreeInfo tree() {
        return tree;
    }

    /** Cheap, conservative facts for lumber search; the selected tree is expanded and checked again before felling. */
    static TreeCandidateRanker.Candidate rankFacts(
            TaskContext c, TreeFinder.TreeInfo tree, BlockMatcher matcher, boolean collect) {
        FellTreeTask estimate = new FellTreeTask(tree, matcher, 0, collect);
        List<TreeCell> usable = new ArrayList<>(tree.logs().size());
        for (BlockPos pos : tree.logs()) {
            if (!matcher.test(c.level().getBlockState(pos))
                    || !estimate.protection(c, pos).isEmpty()) continue;
            usable.add(cell(pos));
        }

        int safeLogs = 0;
        double climbCost = 0.0;
        double approachCost =
                Vec3.atCenterOf(tree.base()).distanceTo(c.companion().position());
        boolean protectedRoute = usable.isEmpty();
        if (!usable.isEmpty()) {
            TreeCell feet = cell(c.companion().blockPosition());
            List<TreeCell> planningLogs = sample(usable, 64);
            int baseY = usable.stream().mapToInt(TreeCell::y).min().orElse(feet.y());
            estimate.plan = FellPlanner.plan(planningLogs, feet, 0, groundLookup(c, baseY));
            estimate.scaffold = new Scaffold(c.companion());
            int available = estimate.scaffold.available(c);
            FellPlan.Climb viable = estimate.plan.climbs().stream()
                    .filter(candidate -> candidate.scaffoldNeeded() <= MAX_CLIMB)
                    .filter(candidate -> candidate.scaffoldNeeded() <= available)
                    .filter(candidate -> estimate.columnProblem(c, candidate).isEmpty())
                    .findFirst()
                    .orElse(null);
            if (viable != null) {
                safeLogs = viable.logs().size();
                approachCost = Vec3.atCenterOf(new BlockPos(
                                viable.column().x(),
                                viable.column().y(),
                                viable.column().z()))
                        .distanceTo(c.companion().position());
                climbCost = viable.scaffoldNeeded() * 3.0;
            } else {
                Vec3 eyes = c.companion().getEyePosition();
                safeLogs = (int) usable.stream()
                        .map(FellTreeTask::pos)
                        .filter(pos -> eyes.distanceTo(Vec3.atCenterOf(pos)) <= FellPlanner.REACH)
                        .count();
            }
        }

        boolean collectionKnown = collect
                && !protectedRoute
                && tree.logs().size() <= 64
                && safeLogs > 0
                && landsSafely((ServerLevel) c.level(), tree.base())
                && tree.logs().stream()
                        .allMatch(pos -> Math.abs(pos.getX() - tree.base().getX()) <= SWEEP_RADIUS
                                && Math.abs(pos.getZ() - tree.base().getZ()) <= SWEEP_RADIUS);
        int safelyCollectible = collectionKnown ? Math.min(tree.logs().size(), safeLogs) : 0;
        double collectionCost = tree.logs().size() * 0.25 + tree.distance() * 0.05;
        TreeCandidateRanker.Kind kind = switch (tree.kind()) {
            case STANDING_TREE -> TreeCandidateRanker.Kind.STANDING_TREE;
            case FLOATING -> TreeCandidateRanker.Kind.FLOATING;
            case STUMP -> TreeCandidateRanker.Kind.STUMP;
            case LOG_STRUCTURE -> TreeCandidateRanker.Kind.LOG_STRUCTURE;
        };
        return new TreeCandidateRanker.Candidate(
                cell(tree.base()),
                tree.type(),
                kind,
                tree.logs().size(),
                safelyCollectible,
                approachCost,
                climbCost,
                collectionCost,
                true,
                collectionKnown,
                protectedRoute);
    }

    /** Samples an oversized visible cluster across its full height while keeping planner work bounded. */
    private static List<TreeCell> sample(List<TreeCell> cells, int limit) {
        if (cells.size() <= limit) return cells;
        List<TreeCell> sorted = cells.stream().distinct().sorted().toList();
        List<TreeCell> sample = new ArrayList<>(limit);
        for (int index = 0; index < limit; index++) {
            int selected = (int) ((long) index * (sorted.size() - 1) / (limit - 1));
            sample.add(sorted.get(selected));
        }
        return List.copyOf(sample);
    }

    int limit() {
        return limit;
    }

    boolean collect() {
        return collect;
    }

    int cutCount() {
        return cutCount;
    }

    int total() {
        return total;
    }

    Set<BlockPos> remainingLogs() {
        return Set.copyOf(remaining);
    }

    @Override
    public void start(TaskContext c) {
        startTick = c.level().getGameTime();
        productMatcher = ItemMatcher.parse(matcher.label()).orElse(null);
        prepare(c);
    }

    /**
     * Builds the plan and refuses what cannot be done before a block is placed: a tree with no free side, a climb above
     * the cap, an empty bag, or a tree whose every log is protected.
     */
    private void prepare(TaskContext c) {
        List<BlockPos> usable = new ArrayList<>();
        for (BlockPos pos : tree.logs()) {
            String reason = protection(c, pos);
            if (reason.isEmpty()) {
                usable.add(pos);
            } else {
                blacklist.put(pos, reason);
            }
        }
        if (usable.isEmpty()) {
            refuse("every log of the " + label + " tree at " + coords(tree.base()) + " is protected");
            return;
        }
        BlockPos feet = c.companion().blockPosition();
        int baseY = usable.stream().mapToInt(BlockPos::getY).min().orElse(feet.getY());
        plan = FellPlanner.plan(
                usable.stream().map(FellTreeTask::cell).toList(),
                new TreeCell(feet.getX(), feet.getY(), feet.getZ()),
                limit,
                groundLookup(c, baseY));
        if (plan.climbs().isEmpty()) {
            refuse("there is no clear side to climb the " + label + " tree at " + coords(tree.base()));
            return;
        }
        // The climb cost is checked per candidate in chooseClimb, which also skips an unusable side; refusing here on
        // the first candidate alone would give up on a tree another side, or the ground, can still cut.
        scaffold = new Scaffold(c.companion());
        phase = Phase.WALK;
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        scanDropWindows(c);
        if (!producedDrops.isEmpty()) {
            // An empty entity filter would mean "take anything" to DropCollector; before the first own drop there is
            // nothing to take, and after it the set is the provenance.
            DropCollector.pickupAtFeet(c, FEET_RADIUS, null, producedDrops);
        }
        if (!refusal.isEmpty() && !finished) {
            return finish(c, TaskStatus.FAILED, refusal);
        }
        return switch (phase) {
            case WALK -> walk(c);
            case CLIMB -> climb(c);
            case CUT -> cut(c);
            case CLEANUP -> cleanup(c);
            case SWEEP -> sweep(c);
            case DONE -> pendingStatus != null ? pendingStatus : TaskStatus.FAILED;
        };
    }

    /** Picks the first climb side the world allows and walks to the foot of its column. */
    private TaskStatus walk(TaskContext c) {
        if (climb == null && !chooseClimb(c)) {
            return TaskStatus.RUNNING;
        }
        BlockPos column = pos(climb.column());
        if (mover == null) {
            mover = new MoveHelper(1.0, 0.3, false);
        }
        MoveHelper.State state = mover.tick(c, Vec3.atBottomCenterOf(column));
        if (state == MoveHelper.State.ARRIVED) {
            BlockPos feet = c.companion().blockPosition();
            mover.stop(c);
            mover = null;
            if (feet.getX() == column.getX() && feet.getZ() == column.getZ()) {
                phase = Phase.CLIMB;
                return TaskStatus.RUNNING;
            }
            if (++moveAttempts >= MAX_WALK_ATTEMPTS) {
                nextClimb();
            }
        } else if (state == MoveHelper.State.STUCK) {
            mover.reset(c);
            if (++moveAttempts >= MAX_WALK_ATTEMPTS) {
                nextClimb();
            }
        }
        return TaskStatus.RUNNING;
    }

    /**
     * Accepts the next climb column whose world column is usable and whose climb the bag can pay for. Returns false
     * once every side has been refused, with {@link #refusal} set.
     */
    private boolean chooseClimb(TaskContext c) {
        String last = "";
        while (candidateIndex < plan.climbs().size()) {
            FellPlan.Climb candidate = plan.climbs().get(candidateIndex);
            String problem = columnProblem(c, candidate);
            if (!problem.isEmpty()) {
                if (last.isEmpty()) {
                    last = problem;
                }
                candidateIndex++;
                continue;
            }
            int need = candidate.scaffoldNeeded();
            if (need > MAX_CLIMB) {
                last = "the " + label + " tree needs " + need + " blocks of climbing, more than the " + MAX_CLIMB
                        + " you can build";
                candidateIndex++;
                continue;
            }
            int available = scaffold.available(c);
            if (available < need) {
                last = "You (the companion) need " + need + " blocks of dirt or cobblestone to climb the " + label
                        + " tree, you have " + available;
                candidateIndex++;
                continue;
            }
            refusal = "";
            climb = candidate;
            stages = candidate.stages();
            moveAttempts = 0;
            return true;
        }
        String reason = "there is no clear side to climb the " + label + " tree at " + coords(tree.base())
                + (last.isEmpty() ? "" : ": " + last);
        if (groundReaches(c)) {
            // No column can be climbed, but the lower logs are within reach from where it stands: cut those rather
            // than leaving the whole tree untouched.
            climb = null;
            stages = List.of();
            stageIndex = 0;
            logIndex = 0;
            refusal = "";
            phase = Phase.CUT;
            return false;
        }
        refuse(reason);
        return false;
    }

    /** Whether a remaining log is within arm's reach from where the companion stands. */
    private boolean groundReaches(TaskContext c) {
        Vec3 eyes = c.companion().getEyePosition();
        for (BlockPos log : remaining) {
            if (blacklist.containsKey(log) || !c.companion().hands().canInteract(log)) {
                continue;
            }
            if (eyes.distanceTo(Vec3.atCenterOf(log)) <= FellPlanner.REACH) {
                return true;
            }
        }
        return false;
    }

    /** The feet cell each candidate column can stand in near the tree's base, read from the world once per plan. */
    private static FellPlanner.ColumnGround groundLookup(TaskContext c, int baseY) {
        ServerLevel level = c.level();
        return (x, z, nearY) -> columnFeetY(level, x, z, nearY, baseY);
    }

    /**
     * The standable cell of one climb column: a solid floor with free or clearable feet, searched from two blocks above
     * the tree's base down to four below it. A column with nothing better keeps the planner's default, so a floating
     * tree and an unloaded column behave as before.
     */
    private static int columnFeetY(ServerLevel level, int x, int z, int nearY, int baseY) {
        for (int y = baseY + 2; y >= baseY - 4; y--) {
            BlockPos feet = new BlockPos(x, y, z);
            BlockPos floor = feet.below();
            if (!level.hasChunkAt(feet) || !level.hasChunkAt(floor)) continue;
            BlockState below = level.getBlockState(floor);
            if (below.getCollisionShape(level, floor).isEmpty()
                    || !below.getFluidState().isEmpty()) continue;
            BlockState state = level.getBlockState(feet);
            if (passable(level, feet, state) || clearable(state)) {
                return y;
            }
        }
        return nearY;
    }

    /** Why the column cannot be climbed, or empty when it can: standable ground and every cell free or clearable. */
    private String columnProblem(TaskContext c, FellPlan.Climb candidate) {
        ServerLevel level = c.level();
        BlockPos base = pos(candidate.column());
        BlockPos floor = base.below();
        if (!level.hasChunkAt(base) || !level.hasChunkAt(floor)) {
            return "the ground at " + coords(base) + " is not loaded";
        }
        BlockState floorState = level.getBlockState(floor);
        if (floorState.getCollisionShape(level, floor).isEmpty()
                || !floorState.getFluidState().isEmpty()) {
            return "there is no solid ground at " + coords(base);
        }
        String foot = protection(c, base);
        if (!foot.isEmpty()) {
            return "the foot of the climb at " + coords(base) + " is " + foot;
        }
        for (int y = base.getY(); y <= candidate.climbFeetY() + 1; y++) {
            BlockPos pos = new BlockPos(base.getX(), y, base.getZ());
            if (!level.hasChunkAt(pos)) {
                return "the climb at " + coords(pos) + " is not loaded";
            }
            BlockState state = level.getBlockState(pos);
            if (passable(level, pos, state)) {
                continue;
            }
            if (!clearable(state)) {
                return blockId(level, pos) + " blocks the climb at " + coords(pos);
            }
            String leaves = protection(c, pos);
            if (!leaves.isEmpty()) {
                return "the leaves at " + coords(pos) + " are " + leaves;
            }
        }
        return "";
    }

    /** Climbs one block at a time, clearing the leaves in the next two cells as it goes. */
    private TaskStatus climb(TaskContext c) {
        BlockPos feet = c.companion().blockPosition();
        int target = climb.climbFeetY();
        // A jump puts the feet at the target while the companion is still airborne with no block under it; it falls
        // back
        // one block and then cuts from a stance that no longer reaches the top logs. The climb ends on the ground.
        if (feet.getY() >= target && c.companion().onGround()) {
            phase = Phase.CUT;
            return TaskStatus.RUNNING;
        }
        if (breaker != null) {
            return breakClearing(c);
        }
        for (BlockPos cell : List.of(feet.above(), feet.above(2))) {
            BlockState state = c.level().getBlockState(cell);
            if (passable(c.level(), cell, state)) {
                continue;
            }
            if (clearable(state) && c.companion().hands().canInteract(cell) && !PlaceGuard.protects(c, cell)) {
                breaker = new BlockBreaker(cell, FellTreeTask::clearable, false, false)
                        .protectRoute(PROTECTED_ROUTE_BLOCKS);
                return TaskStatus.RUNNING;
            }
            refusal = "You (the companion) can't climb through " + blockId(c.level(), cell) + " at " + coords(cell);
            return TaskStatus.RUNNING;
        }
        int left = target - feet.getY();
        if (left > 0 && scaffold.available(c) < left) {
            refusal = "You (the companion) ran out of dirt or cobblestone while climbing the " + label + " tree";
            return TaskStatus.RUNNING;
        }
        switch (scaffold.pillarTo(c, Math.min(target, feet.getY() + 1), MAX_CLIMB)) {
            case CLIMBING -> {
                return TaskStatus.RUNNING;
            }
            case READY -> {
                if (c.companion().blockPosition().getY() >= target
                        && c.companion().onGround()) {
                    phase = Phase.CUT;
                }
                return TaskStatus.RUNNING;
            }
            case FAILED -> {
                refusal = "You (the companion) couldn't climb the " + label + " tree: " + scaffold.failure();
                return TaskStatus.RUNNING;
            }
        }
        return TaskStatus.RUNNING;
    }

    /** Digs one leaf or vine out of the climb column. */
    private TaskStatus breakClearing(TaskContext c) {
        switch (breaker.tick(c)) {
            case WORKING -> {
                return TaskStatus.RUNNING;
            }
            case BROKEN, GONE -> {
                breaker = null;
                return TaskStatus.RUNNING;
            }
            default -> {
                BlockPos cell = breaker.target() != null
                        ? breaker.target()
                        : breaker.candidates().get(0);
                breaker = null;
                refusal = "You (the companion) can't clear " + coords(cell) + " on the way up the " + label + " tree";
                return TaskStatus.RUNNING;
            }
        }
    }

    /** Cuts the planned stages, descending as needed. */
    private TaskStatus cut(TaskContext c) {
        if (rescue(c)) {
            return TaskStatus.RUNNING;
        }
        while (stageIndex < stages.size()) {
            FellPlan.Stage stage = stages.get(stageIndex);
            if (logIndex >= stage.logs().size()) {
                stageIndex++;
                logIndex = 0;
                continue;
            }
            if (logIndex == 0 && c.companion().blockPosition().getY() > stage.feetY()) {
                Scaffold.State down = scaffold.descendTo(c, stage.feetY());
                if (down == Scaffold.State.CLIMBING) {
                    return TaskStatus.RUNNING;
                }
                // A step that cannot be taken leaves the companion where it is; the logs it cannot reach are named.
            }
            BlockPos target = pos(stage.logs().get(logIndex));
            if (!c.level().hasChunkAt(target)) {
                if (++chunkWait <= 40) {
                    return TaskStatus.RUNNING;
                }
                chunkWait = 0;
                skipped.put(target, "not loaded");
                remaining.remove(target);
                logIndex++;
                continue;
            }
            chunkWait = 0;
            if (!matcher.test(c.level().getBlockState(target))) {
                // A log this felling already cut to uncover the one above it is done, not missing.
                if (!taken.contains(target)) {
                    skipped.put(target, "changed");
                    remaining.remove(target);
                }
                logIndex++;
                continue;
            }
            if (blacklist.containsKey(target)) {
                logIndex++;
                continue;
            }
            if (breaker == null) {
                supportRetry = false;
                breaking = blockerFirst(c, target);
                breaker = new BlockBreaker(
                                List.of(breaking), matcher::test, true, false, true, false, null, SoftCover::isCover)
                        .protectRoute(PROTECTED_ROUTE_BLOCKS);
            }
            BlockPos aimed = breaking;
            switch (breaker.tick(c)) {
                case WORKING -> {
                    return TaskStatus.RUNNING;
                }
                case BROKEN -> {
                    breaker = null;
                    breaking = null;
                    lastBroken = aimed;
                    taken.add(aimed);
                    remaining.remove(aimed);
                    cutCount++;
                    recordDrops(c, aimed);
                    adopt(c, aimed);
                    if (aimed.equals(target)) {
                        logIndex++;
                    }
                }
                case GONE -> {
                    breaker = null;
                    breaking = null;
                    if (aimed.equals(target)) {
                        logIndex++;
                    }
                }
                case UNREACHABLE -> {
                    breaker = null;
                    breaking = null;
                    if (blockerRevealed(c, aimed)) {
                        return TaskStatus.RUNNING;
                    }
                    blacklist.put(aimed, "out of reach");
                    if (aimed.equals(target)) {
                        logIndex++;
                    }
                }
                case PROTECTED -> {
                    if (!supportRetry && breaker.refusal() instanceof MiningRefusal.OwnSupport own && own.safeDrop()) {
                        supportRetry = true;
                        breaker.stop(c);
                        breaker = breaker.allowingSupport().protectRoute(PROTECTED_ROUTE_BLOCKS);
                        return TaskStatus.RUNNING;
                    }
                    breaker = null;
                    breaking = null;
                    String reason = protection(c, aimed);
                    blacklist.put(aimed, reason.isEmpty() ? "protected" : reason);
                    if (aimed.equals(target)) {
                        logIndex++;
                    }
                }
                case OUT_OF_SIGHT -> {
                    breaker = null;
                    breaking = null;
                    if (blockerRevealed(c, aimed)) {
                        return TaskStatus.RUNNING;
                    }
                    blacklist.put(aimed, "out of sight");
                    if (aimed.equals(target)) {
                        logIndex++;
                    }
                }
            }
        }
        return extras(c);
    }

    /** Cuts what the plan did not cover, such as a log the first scan missed, from where the companion stands. */
    private TaskStatus extras(TaskContext c) {
        if (rescue(c)) {
            return TaskStatus.RUNNING;
        }
        List<BlockPos> left = new ArrayList<>();
        for (BlockPos pos : remaining) {
            if (!blacklist.containsKey(pos)) {
                left.add(pos);
            }
        }
        left.sort(Comparator.comparingInt(BlockPos::getY));
        for (BlockPos target : left) {
            if (limit > 0 && cutCount >= limit) {
                break;
            }
            if (breaker == null) {
                supportRetry = false;
                breaking = blockerFirst(c, target);
                breaker = new BlockBreaker(
                                List.of(breaking), matcher::test, true, false, true, false, null, SoftCover::isCover)
                        .protectRoute(PROTECTED_ROUTE_BLOCKS);
            }
            BlockPos aimed = breaking;
            switch (breaker.tick(c)) {
                case WORKING -> {
                    return TaskStatus.RUNNING;
                }
                case BROKEN -> {
                    breaker = null;
                    breaking = null;
                    lastBroken = aimed;
                    taken.add(aimed);
                    remaining.remove(aimed);
                    cutCount++;
                    recordDrops(c, aimed);
                    adopt(c, aimed);
                }
                case GONE -> {
                    breaker = null;
                    breaking = null;
                    if (remaining.remove(target) && !taken.contains(target)) {
                        skipped.put(target, "gone");
                    }
                }
                case UNREACHABLE -> {
                    breaker = null;
                    breaking = null;
                    blacklist.put(aimed, "out of reach");
                }
                case PROTECTED -> {
                    if (!supportRetry && breaker.refusal() instanceof MiningRefusal.OwnSupport own && own.safeDrop()) {
                        supportRetry = true;
                        breaker.stop(c);
                        breaker = breaker.allowingSupport().protectRoute(PROTECTED_ROUTE_BLOCKS);
                        return TaskStatus.RUNNING;
                    }
                    breaker = null;
                    breaking = null;
                    String reason = protection(c, aimed);
                    blacklist.put(aimed, reason.isEmpty() ? "protected" : reason);
                }
                case OUT_OF_SIGHT -> {
                    breaker = null;
                    breaking = null;
                    blacklist.put(aimed, "out of sight");
                }
            }
        }
        if (limit > 0 && cutCount >= limit) {
            return finish(
                    c, resultStatus(cutCount), "felled " + cutCount + " of " + total + " " + label + " logs (limit)");
        }
        if (settleTicks < RESCUE_SETTLE_TICKS) {
            settleTicks++;
            // The last logs drop after the cut: give the items time to land on the canopy and rescue what it holds.
            if (rescue(c) || dropsFalling(c)) {
                return TaskStatus.RUNNING;
            }
        }
        for (BlockPos pos : remaining) {
            blacklist.putIfAbsent(pos, "unreachable");
        }
        return finish(c, resultStatus(cutCount), report(cutCount, total, label, skipped.size(), blacklist));
    }

    /**
     * The log to cut next: {@code target} itself, or the lowest log of this felling that hides it. Crown-first order
     * asks for the far top corner of a wide trunk from below, where the logs underneath hide it from every aim; they
     * belong to the same tree, so the lowest one is cut first and the planned log follows. Cover is skipped: the
     * breaker clears leaves itself. Returns the current log when something else hides it, so the breaker reports the
     * refusal for the log the plan asked for.
     */
    private BlockPos blockerFirst(TaskContext c, BlockPos target) {
        BlockPos current = target;
        for (int depth = 0; depth < MAX_BLOCKER_DEPTH; depth++) {
            if (Sight.canSee(c.level(), c.companion(), current)) {
                return current;
            }
            BlockPos next = null;
            for (BlockPos blocker : Sight.obstructions(c.level(), c.companion(), current)) {
                BlockState state = c.level().getBlockState(blocker);
                if (SoftCover.isCover(state)) {
                    continue;
                }
                if (!remaining.contains(blocker)
                        || blacklist.containsKey(blocker)
                        || !matcher.test(state)
                        || c.companion().getEyePosition().distanceTo(Vec3.atCenterOf(blocker)) > Approach.REACH) {
                    return current;
                }
                if (next == null || blocker.getY() < next.getY()) {
                    next = blocker;
                }
            }
            if (next == null) {
                return current;
            }
            current = next;
        }
        return current;
    }

    /**
     * Whether clearing the cover just revealed an own log in front of {@code aimed}: the breaker then gives up on the
     * planned log, but the log that now hides it can be cut first and the planned one follows. The next tick recomputes
     * the breaker from the planned target, so this only says "try again". A blocker that is already blacklisted is
     * not offered again, so an unreachable pair cannot loop.
     */
    private boolean blockerRevealed(TaskContext c, BlockPos aimed) {
        BlockPos blocker = blockerFirst(c, aimed);
        return !blocker.equals(aimed) && remaining.contains(blocker) && !blacklist.containsKey(blocker);
    }

    /** Removes the column from the top down before the task finishes. */
    private TaskStatus cleanup(TaskContext c) {
        if (scaffold.takeDown(c) == Scaffold.State.CLIMBING) {
            return TaskStatus.RUNNING;
        }
        switch (scaffold.removeAll()) {
            case CLIMBING -> {
                return TaskStatus.RUNNING;
            }
            case READY -> {
                if (scaffold.used() > 0) {
                    summary += " and removed";
                }
                return startSweep(c);
            }
            case FAILED -> {
                summary += "; left " + scaffold.left() + " scaffold blocks"
                        + (scaffold.failure().isBlank() ? "" : " (" + scaffold.failure() + ")");
                pendingStatus = TaskStatus.FAILED;
                return startSweep(c);
            }
        }
        return TaskStatus.RUNNING;
    }

    private TaskStatus sweep(TaskContext c) {
        if (sweep.tick(c) == DropCollector.State.DONE) {
            boolean leftBehind = !sweep.leftovers().isEmpty() && sweepRounds + 1 < MAX_SWEEP_ROUNDS;
            sweep = null;
            if (leftBehind) {
                sweepRounds++;
                return startSweep(c);
            }
            phase = Phase.DONE;
            return pendingStatus;
        }
        return TaskStatus.RUNNING;
    }

    /** Ends the task, first removing the scaffold it placed; the summary carries the counters and the refusals. */
    private TaskStatus finish(TaskContext c, TaskStatus status, String text) {
        finished = true;
        summary = text + counters(c);
        pendingStatus = status;
        if (scaffold != null && !scaffold.placed().isEmpty()) {
            phase = Phase.CLEANUP;
            return TaskStatus.RUNNING;
        }
        if (refusal.isEmpty() && (scaffold == null || scaffold.used() > 0 || cutCount > 0)) {
            return startSweep(c);
        }
        phase = Phase.DONE;
        return pendingStatus;
    }

    private String counters(TaskContext c) {
        StringBuilder text = new StringBuilder();
        text.append(" in ").append(c.level().getGameTime() - startTick).append(" ticks");
        if (scaffold != null && scaffold.used() > 0) {
            text.append("; ").append(scaffold.used()).append(" scaffold blocks placed");
        }
        if (!skipped.isEmpty()) {
            text.append("; ")
                    .append(skipped.size())
                    .append(skipped.size() == 1 ? " log" : " logs")
                    .append(" were not there when reached");
        }
        if (!blacklist.isEmpty()) {
            text.append("; ")
                    .append(blacklist.size())
                    .append(blacklist.size() == 1 ? " log" : " logs")
                    .append(" could not be cut");
            int shown = 0;
            for (Map.Entry<BlockPos, String> entry : blacklist.entrySet()) {
                if (shown++ == 3) {
                    break;
                }
                text.append(shown == 1 ? " (" : "; ")
                        .append(entry.getValue())
                        .append(" at ")
                        .append(coords(entry.getKey()));
            }
            text.append(')');
        }
        return text.toString();
    }

    /**
     * The status a felling reports: a tree that gave at least one log is a success even when the rest is out of reach,
     * so one unreachable log does not block a plan that already delivered real work. Only a tree that gave nothing
     * fails; a refusal before the first cut stays a failure through its own path.
     */
    static TaskStatus resultStatus(int cutCount) {
        return cutCount > 0 ? TaskStatus.SUCCESS : TaskStatus.FAILED;
    }

    /**
     * The sentence a felling reports: what came down, what was not there when reached, and what is still standing with
     * the coordinates of the first three such logs. The shortfall names the reason it has for the cells it lists: the
     * shared reason when every standing log has one, otherwise the reason of the first listed log, with the existing
     * counters sentence carrying the full per-cell breakdown. The wording is pure so it can be pinned without a world,
     * as {@code MineReport} does for a pointed mine; the task appends its own counters.
     *
     * @param left the standing logs by position, with the reason each one was not cut, in the order they should be
     *     named
     */
    static String report(int cutCount, int total, String label, int skipped, Map<BlockPos, String> left) {
        String text = "felled " + cutCount + " of " + total + " " + label + " logs";
        if (skipped > 0) {
            text += "; skipped " + skipped + " that " + (skipped == 1 ? "was" : "were") + " not there when reached";
        }
        if (!left.isEmpty()) {
            // The map is ordered by the caller, so the first value is the reason of the first listed log whether the
            // causes agree or not.
            String reason = left.values().iterator().next();
            text += "; left " + left.size() + " " + reason + " at ";
            int shown = 0;
            for (BlockPos pos : left.keySet()) {
                if (shown == MAX_SHORTFALL_COORDS) {
                    // The count is of the standing logs, not of the coordinates named.
                    text += " and " + (left.size() - shown) + " more";
                    break;
                }
                if (shown > 0) {
                    text += ", ";
                }
                text += coords(pos);
                shown++;
            }
        }
        return text;
    }

    /**
     * Rescues a drop the canopy holds: when an item rests on a leaf instead of the ground, the leaf directly under it
     * is broken through the same breaker everything else uses, so the item falls where the sweep can take it. Leaves
     * only, one at a time, capped per tree and per drop, and a drop that refused is never tried again.
     *
     * @return true while the rescue wants the task to keep running
     */
    private boolean rescue(TaskContext c) {
        if (!collect || cutCount == 0 || rescueCount >= MAX_RESCUES) {
            return false;
        }
        if (rescue != null) {
            switch (rescue.tick(c)) {
                case WORKING -> {
                    return true;
                }
                case BROKEN, GONE -> {
                    rescue = null;
                    rescuing = null;
                    rescueCount++;
                }
                default -> {
                    rescue = null;
                    if (rescuing != null) {
                        rescuedDrops.add(rescuing);
                    }
                    rescuing = null;
                }
            }
            return true;
        }
        if (c.level().getGameTime() < nextRescueScan) {
            return false;
        }
        nextRescueScan = c.level().getGameTime() + RESCUE_SCAN_TICKS;
        ItemEntity drop = stranded(c);
        if (drop == null) {
            return false;
        }
        BlockPos leaf = supportOf(drop);
        int attempts = rescueAttempts.getOrDefault(drop.getUUID(), 0);
        if (attempts >= MAX_LEAVES_PER_DROP
                || !c.companion().hands().canInteract(leaf)
                || PlaceGuard.protects(c, leaf)
                || !landsSafely(c.level(), leaf)
                || c.companion().getEyePosition().distanceTo(Vec3.atCenterOf(leaf)) > Approach.REACH
                || !Sight.canSee(c.level(), c.companion(), leaf)) {
            rescuedDrops.add(drop.getUUID());
            return true;
        }
        producedDrops.add(drop.getUUID());
        rescueAttempts.put(drop.getUUID(), attempts + 1);
        rescuing = drop.getUUID();
        rescue = new BlockBreaker(List.of(leaf), state -> state.is(BlockTags.LEAVES), true, false, false)
                .protectRoute(PROTECTED_ROUTE_BLOCKS);
        return true;
    }

    /** The box the sweep works in: the tree's base, wide enough for the crown, tall enough for the trunk. */
    private AABB sweepBox() {
        Vec3 centre = Vec3.atCenterOf(tree.base());
        return new AABB(centre, centre).inflate(SWEEP_RADIUS, tree.height() + 4, SWEEP_RADIUS);
    }

    /** Whether an item inside the sweep is still on its way down, so the rescue has nothing to decide yet. */
    private boolean dropsFalling(TaskContext c) {
        return !c.level()
                .getEntitiesOfClass(
                        ItemEntity.class,
                        sweepBox(),
                        e -> !e.isRemoved()
                                && !e.onGround()
                                && e.getAge() < 40
                                && (producedDrops.contains(e.getUUID())
                                        || productMatcher != null && productMatcher.test(e.getItem())))
                .isEmpty();
    }

    /** The nearest settled drop inside the sweep that rests on a leaf and is not given up on yet. */
    private ItemEntity stranded(TaskContext c) {
        List<ItemEntity> candidates = c
                .level()
                .getEntitiesOfClass(
                        ItemEntity.class,
                        sweepBox(),
                        e -> !e.isRemoved()
                                && e.onGround()
                                && !rescuedDrops.contains(e.getUUID())
                                && (producedDrops.contains(e.getUUID())
                                        || productMatcher != null && productMatcher.test(e.getItem()))
                                && c.companion().canCollect(e))
                .stream()
                .sorted(Comparator.comparingDouble(e -> e.distanceToSqr(c.companion())))
                .toList();
        if (candidates.isEmpty()) {
            return null;
        }
        List<TreeCell> supports = new ArrayList<>(candidates.size());
        for (ItemEntity drop : candidates) {
            BlockPos support = supportOf(drop);
            supports.add(new TreeCell(support.getX(), support.getY(), support.getZ()));
        }
        List<TreeCell> leaves = CanopyRescue.targets(
                supports,
                (x, y, z) -> c.level().getBlockState(new BlockPos(x, y, z)).is(BlockTags.LEAVES),
                1);
        if (leaves.isEmpty()) {
            return null;
        }
        TreeCell support = leaves.get(0);
        for (ItemEntity drop : candidates) {
            BlockPos at = supportOf(drop);
            if (at.getX() == support.x() && at.getY() == support.y() && at.getZ() == support.z()) {
                return drop;
            }
        }
        return null;
    }

    /** The block an item rests on: an item standing on a boundary otherwise names the cell above its support. */
    private static BlockPos supportOf(ItemEntity drop) {
        return BlockPos.containing(drop.getX(), drop.getY() - 0.05, drop.getZ());
    }

    /** Whether the column under a leaf ends on ground an item survives on within the bounded scan. */
    private static boolean landsSafely(ServerLevel level, BlockPos leaf) {
        BlockPos pos = leaf.below();
        for (int i = 0; i < MAX_LANDING_SCAN && level.hasChunkAt(pos) && pos.getY() >= level.getMinY(); i++) {
            BlockState state = level.getBlockState(pos);
            if (LevelCellView.destroysItems(state)) {
                return false;
            }
            if (!state.getCollisionShape(level, pos).isEmpty()
                    || !state.getFluidState().isEmpty()) {
                return true;
            }
            pos = pos.below();
        }
        return false;
    }

    private TaskStatus startSweep(TaskContext c) {
        if (!collect || cutCount == 0 || producedDrops.isEmpty()) {
            phase = Phase.DONE;
            return pendingStatus;
        }
        // The drops of a high log land at the foot of the tree, so the sweep is centred on the ground there.
        BlockPos from = lastBroken != null ? lastBroken : tree.base();
        sweep = new DropCollector(
                Vec3.atCenterOf(new BlockPos(from.getX(), tree.base().getY(), from.getZ())),
                SWEEP_RADIUS,
                null,
                producedDrops);
        phase = Phase.SWEEP;
        return TaskStatus.RUNNING;
    }

    /** Why a log must not be cut, or empty when it may be. */
    private String protection(TaskContext c, BlockPos pos) {
        if (!c.companion().hands().canInteract(pos)) {
            return "protected by the server";
        }
        var place = PlaceGuard.protecting(c, pos);
        if (place != null) {
            return "inside the " + place.kind().name().toLowerCase(java.util.Locale.ROOT) + " place \"" + place.name()
                    + "\" (r=" + place.radius() + ")";
        }
        return "";
    }

    private void nextClimb() {
        if (climb != null) {
            candidateIndex++;
        }
        climb = null;
        mover = null;
        moveAttempts = 0;
    }

    private void refuse(String reason) {
        refusal = reason;
        phase = Phase.DONE;
    }

    /** Records the items a break just produced, and keeps scanning its cell for the vanilla spawn window. */
    private void recordDrops(TaskContext c, BlockPos broken) {
        dropWindows.put(broken, c.level().getGameTime() + DROP_WINDOW_TICKS);
        scanProduced(c, broken);
    }

    private void scanDropWindows(TaskContext c) {
        if (dropWindows.isEmpty()) {
            return;
        }
        long now = c.level().getGameTime();
        var iterator = dropWindows.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (now > entry.getValue()) {
                iterator.remove();
                continue;
            }
            scanProduced(c, entry.getKey());
        }
    }

    private void scanProduced(TaskContext c, BlockPos broken) {
        // A crown log can fall more than the vanilla spawn radius before the window ends, so scan the whole tree
        // footprint for a young item of this tree's product. An owner's old stack in the same box stays untouched.
        AABB box = productMatcher == null ? new AABB(broken).inflate(2.0) : sweepBox();
        for (ItemEntity drop : c.level()
                .getEntitiesOfClass(
                        ItemEntity.class,
                        box,
                        e -> !e.isRemoved()
                                && e.getAge() <= 20
                                && (productMatcher == null || productMatcher.test(e.getItem())))) {
            producedDrops.add(drop.getUUID());
        }
    }

    /** Takes in logs next to the one just broken that the first scan did not see, such as past an unloaded chunk. */
    private void adopt(TaskContext c, BlockPos broken) {
        for (var side : net.minecraft.core.Direction.values()) {
            BlockPos near = broken.relative(side);
            if (!known.contains(near)
                    && c.level().hasChunkAt(near)
                    && matcher.test(c.level().getBlockState(near))) {
                BlockPos pos = near.immutable();
                known.add(pos);
                remaining.add(pos);
                total++;
            }
        }
    }

    @Override
    public void stop(TaskContext c) {
        if (mover != null) {
            mover.stop(c);
            mover = null;
        }
        if (breaker != null) {
            breaker.stop(c);
            breaker = null;
            breaking = null;
        }
        if (sweep != null) {
            sweep.stop(c);
            sweep = null;
        }
        if (rescue != null) {
            rescue.stop(c);
            rescue = null;
            rescuing = null;
        }
        if (scaffold != null) {
            scaffold.stop();
        }
    }

    /** A cancelled felling takes its column down like a cancelled build. */
    @Override
    public Task cleanupAfterCancel(TaskContext c) {
        return scaffold == null || scaffold.placed().isEmpty() ? null : new ScaffoldCleanupTask(scaffold.placed());
    }

    @Override
    public String saveData() {
        return TreeCheckpoints.encode(this);
    }

    @Override
    public String describe() {
        BlockPos base = tree.base();
        return "felling " + label + " tree at " + base.getX() + " " + base.getY() + " " + base.getZ();
    }

    @Override
    public String debugStatus() {
        return "phase=" + phase + " climbFeet=" + (climb != null ? climb.climbFeetY() : "-") + " stage="
                + stageIndex + "/" + stages.size() + " stageFeet="
                + (stageIndex < stages.size() ? stages.get(stageIndex).feetY() : -1) + " log=" + logIndex
                + " breaker=" + (breaker != null ? String.valueOf(breaker.target()) : "-") + " placed="
                + (scaffold != null ? scaffold.used() : -1) + " attempted=" + cutCount + "/" + total + " refusal="
                + refusal + (sweep != null ? ", collecting drops " + sweep.debugStatus() : "");
    }

    @Override
    public List<WorkSet> debugWorkSets() {
        List<WorkCell> cells = new ArrayList<>(known.size());
        Set<BlockPos> planned = new HashSet<>();
        if (plan != null) {
            for (TreeCell cell : plan.cutOrder()) planned.add(pos(cell));
        }
        BlockPos next = null;
        if (stageIndex < stages.size()) {
            FellPlan.Stage stage = stages.get(stageIndex);
            if (logIndex < stage.logs().size()) next = pos(stage.logs().get(logIndex));
        }
        for (BlockPos block : known) {
            WorkStatus status = blacklist.containsKey(block)
                    ? WorkStatus.SKIPPED
                    : !remaining.contains(block)
                            ? WorkStatus.DONE
                            : block.equals(next)
                                    ? WorkStatus.NEXT
                                    : planned.contains(block) ? WorkStatus.PENDING : WorkStatus.SKIPPED;
            cells.add(new WorkCell(
                    block.getX(),
                    block.getY(),
                    block.getZ(),
                    DebugAction.BREAK,
                    status,
                    blacklist.getOrDefault(
                            block, status == WorkStatus.SKIPPED ? "outside selected cut plan" : "Cut log")));
        }
        int doneCount = (int)
                cells.stream().filter(cell -> cell.status() == WorkStatus.DONE).count();
        int nextCount = (int)
                cells.stream().filter(cell -> cell.status() == WorkStatus.NEXT).count();
        int skippedCount = (int) cells.stream()
                .filter(cell -> cell.status() == WorkStatus.SKIPPED)
                .count();
        int pendingCount = cells.size() - doneCount - nextCount - skippedCount;
        return cells.isEmpty()
                ? List.of()
                : List.of(new WorkSet(
                        label + " tree",
                        WorkKind.BLOCKS,
                        cells.size(),
                        doneCount,
                        nextCount,
                        pendingCount,
                        skippedCount,
                        false,
                        cells));
    }

    /** How many leaves the rescue broke for stranded drops; the felling tests read it. */
    public int rescued() {
        return rescueCount;
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private static boolean passable(ServerLevel level, BlockPos pos, BlockState state) {
        return state.getCollisionShape(level, pos).isEmpty()
                && state.getFluidState().isEmpty()
                && state.canBeReplaced();
    }

    private static boolean clearable(BlockState state) {
        return state.is(BlockTags.LEAVES) || state.is(Blocks.VINE);
    }

    private static String blockId(ServerLevel level, BlockPos pos) {
        return net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .getKey(level.getBlockState(pos).getBlock())
                .toString();
    }

    private static TreeCell cell(BlockPos pos) {
        return new TreeCell(pos.getX(), pos.getY(), pos.getZ());
    }

    private static BlockPos pos(TreeCell cell) {
        return new BlockPos(cell.x(), cell.y(), cell.z());
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
