package dev.friendai.features.construction.minecraft.task;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.DebugTarget;
import dev.friendai.debug.WorkCell;
import dev.friendai.debug.WorkKind;
import dev.friendai.debug.WorkSet;
import dev.friendai.debug.WorkSetBudget;
import dev.friendai.debug.WorkSetOrder;
import dev.friendai.debug.WorkStatus;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.blueprint.BlockSpec;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.blueprint.BuildOrder;
import dev.friendai.features.construction.blueprint.PartKind;
import dev.friendai.features.construction.blueprint.PlacementRefusal;
import dev.friendai.features.construction.blueprint.StanceOrder;
import dev.friendai.features.construction.blueprint.StructureParts;
import dev.friendai.features.construction.minecraft.build.BlueprintStore;
import dev.friendai.features.construction.minecraft.build.Materials;
import dev.friendai.features.construction.minecraft.build.Parts;
import dev.friendai.features.construction.minecraft.build.Placement;
import dev.friendai.features.construction.minecraft.build.Reach;
import dev.friendai.features.construction.minecraft.build.Site;
import dev.friendai.features.construction.minecraft.build.SupportNeeds;
import dev.friendai.features.creative.CreativeAction;
import dev.friendai.features.places.PlaceCandidate;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceNames;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.task.interact.PlaceSpot;
import dev.friendai.task.inventory.CreativeItemLease;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BlockBreaker;
import dev.friendai.world.block.Scaffold;
import dev.friendai.world.block.ScaffoldCleanupTask;
import dev.friendai.world.movement.Approach;
import dev.friendai.world.movement.MoveHelper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds a blueprint block by block: checks the site and materials, takes what storage has, clears the natural
 * ground, fills the foundation, then places the blocks in build order, growing bottom-up.
 *
 * <p>The companion never breaks a block a player put there: a foreign block on the site or appearing mid-build fails
 * the task instead.
 */
public final class BuildTask implements Task {
    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/build");
    private static final int PROGRESS_STEP = 25;
    /**
     * Cells a preflight tick may read. A near-limit footprint is scanned over several ticks instead of one, so a large
     * build never blocks the server thread for the whole check.
     */
    private static final int PREFLIGHT_CELLS_PER_TICK = 512;
    /** Ticks between two checkpoint offers; the writer coalesces them anyway, so this only bounds the submit rate. */
    private static final int CHECKPOINT_INTERVAL_TICKS = 20;
    /**
     * Cells a finished build re-reads per tick. The last pass asks every cell the build owns, so a large footprint is
     * verified in slices like the site preflight instead of stalling one server tick.
     */
    private static final int VERIFY_CELLS_PER_TICK = 256;
    /** How many times one planned cell may be rebuilt before the build reports it as still wrong. */
    private static final int MAX_VERIFY_REPAIRS = 2;
    /**
     * Ticks a build waits for its first snapshot to reach the disk before carrying on without it. The checkpoint is
     * best effort and the periodic one that follows carries the same state, so the build never waits on a slow disk
     * longer than this.
     */
    private static final int FIRST_CHECKPOINT_MAX_TICKS = 100;
    /** Ticks a finished failure waits for its record to reach the disk; the write already runs off the tick. */
    private static final int FAILED_RELEASE_MAX_TICKS = 100;
    /** How far a block may be horizontally from the companion for a pillar to bring it into reach. */
    private static final double SCAFFOLD_RANGE = 3.8;
    /** How many stance attempts one cell may cost before the build names it as the cause. */
    private static final int MAX_SELF_ATTEMPTS = 6;
    /** How many passes an entity in the cell is waited out before the build names it. */
    private static final int MAX_ENTITY_ATTEMPTS = 3;
    /** How many ticks one wait for an entity lasts before the next pass. */
    private static final int ENTITY_WAIT_TICKS = 60;
    /** How many horizontal rings a stance search considers. */
    private static final int STANCE_RADIUS = 3;
    /** The sides of a target a pillar may be built on, in a fixed order so the column is reproducible. */
    private static final Direction[] PILLAR_SIDES = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    /** The sides a temporary support is tried on, below first so a block with no support need keeps today's shape. */
    private static final Direction[] SUPPORT_SIDES = {
        Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, Direction.UP
    };
    /** The production way to obtain a missing material; tests replace it to tighten the obtain limits. */
    private static final ObtainFactory DEFAULT_OBTAIN = ObtainFactory.UNAVAILABLE;
    /** Creates the task that obtains one missing material for a build. */
    @FunctionalInterface
    public interface ObtainFactory {
        ObtainFactory UNAVAILABLE = (item, count) -> {
            throw new IllegalStateException("obtain task factory is unavailable");
        };

        Task create(String item, int count);
    }

    private enum Phase {
        /** Placement and the ownership set are computed; no world cell has been read yet. */
        CHECK,
        /** The site is being read in bounded slices; the report and the remaining cells come out of the same pass. */
        SITE,
        TAKE,
        CLEAR,
        FOUNDATION,
        PLACE,
        CLEANUP,
        /** The scaffold is gone; the cells this run placed are read once more before the result is released. */
        VERIFY
    }

    private final Blueprint blueprint;
    /** The selected parts; an empty set means the whole blueprint. */
    private final Set<PartKind> parts;
    /** The blueprint scoped to the selected parts; the full blueprint before the check. */
    private Blueprint buildPlan;
    /** The part analysis of the full blueprint, filled at CHECK for progress and the result line. */
    private StructureParts structure;

    private final BlockPos origin;
    private final Rotation rotation;
    private final boolean clearSite;
    /** Whether missing materials may be harvested or crafted with {@code obtain_item} instead of failing. */
    private final boolean gather;

    private final ObtainFactory obtainFactory;
    private final BuildMaterialSupply supply = new BuildMaterialSupply(new BuildMaterialSupply.Host() {
        @Override
        public TaskStatus fail(TaskContext context, PlacementRefusal refusal, boolean siteFailure) {
            return BuildTask.this.fail(context, refusal, siteFailure);
        }

        @Override
        public int attempt(BlockPos pos) {
            return BuildTask.this.attempt(pos);
        }

        @Override
        public List<Placement.PlacedSpec> remaining(ServerLevel level) {
            return BuildTask.this.remaining(level);
        }

        @Override
        public Site.SiteReport site() {
            return site;
        }

        @Override
        public BlockPos origin() {
            return origin;
        }

        @Override
        public String itemId(Item item) {
            return BuildTask.this.itemId(item);
        }

        @Override
        public Pos toPos(BlockPos pos) {
            return BuildTask.this.toPos(pos);
        }

        @Override
        public void materialsReady() {
            // Every material is in hand: clear the site first when it needs it, then the foundation or the plan.
            phase = clearing.pending() ? Phase.CLEAR : (foundation.isEmpty() ? Phase.PLACE : Phase.FOUNDATION);
        }

        @Override
        public boolean gather() {
            return gather;
        }

        @Override
        public ObtainFactory obtainFactory() {
            return obtainFactory;
        }
    });
    private final int tickLimit;
    /** The file id of this build: kept across a reload so the same in-progress file is resumed. */
    private final String id;
    /** Scaffold blocks a restored build found in the world; recorded, never placed or paid for again. */
    private final List<BlockPos> adoptedScaffold;
    /** The dimension the site is in; a finished build is remembered there. */
    private String dimension = "";
    /** Whether the in-progress file has been written, so later ticks may update it. */
    private boolean inProgressStarted;

    private int writtenScaffoldCount;
    /** The staged site pass; null outside the CHECK and SITE phases. */
    private Site.Staged stagedSite;
    /** One parse per distinct state across this build's placement, support and ownership passes. */
    private Placement.StateCache parseCache;
    /** The cells still wrong when the site pass finished; the first checkpoint and the failure report reuse it. */
    private List<Placement.PlacedSpec> remainingSpecs = List.of();
    /** The store of this build's checkpoints, opened on first use so a failed preflight never creates one. */
    private BlueprintStore checkpoints;
    /** The tick of the last checkpoint and the offers accepted, for {@link #debugStatus()}. */
    private int lastCheckpointTick;

    private int checkpointOffers;
    /** Whether a checkpoint write failure has already been reported, so one episode logs one line. */
    private boolean checkpointFailureReported;

    private Phase phase = Phase.CHECK;
    private String summary = "";
    private int ticks;
    private TaskStatus pendingStatus;
    /** The remaining cells of the first snapshot, waiting until the queued write has reached the disk. */
    private List<BlockPos> firstCheckpoint = List.of();
    /** Ticks the first snapshot has waited; the checkpoint is best effort, so a slow disk never holds the build. */
    private int firstCheckpointTicks;
    /** Whether the record on disk lists the cells that are still wrong; the periodic snapshots leave them out. */
    private boolean remainingKnown;
    /** The last typed refusal, kept so the record of a failed build names the cell that stopped it. */
    private PlacementRefusal lastRefusal;
    /** Whether the record of a failed build was offered, and how long it has waited for the writer. */
    private boolean releaseRequested;

    private int releaseTicks;

    /** The store this build writes its resume record to; a test supplies one whose writer it drains itself. */
    private BlueprintStore recordStore;

    private Placement.PlacedBlueprint placed;
    private Site.SiteReport site;
    /** Blueprint cells that hold a block when the build is done; the scaffold never fills one of them. */
    private Set<BlockPos> plannedCells = Set.of();
    /** The cells this run filled and the states it put there, in completion order, for the last verification pass. */
    private final java.util.LinkedHashMap<BlockPos, BlockState> builtCells = new java.util.LinkedHashMap<>();
    /** The stable snapshot the VERIFY pass walks; taken when the pass starts so a repair cannot shift its cursor. */
    private List<BlockPos> verifyOrder = List.of();
    /** The next cell to read in the VERIFY phase; the pass is a cursor over {@link #verifyOrder}. */
    private int verifyCursor;
    /** Planned cells found wrong by the last completed verification, each still holding the state the pass expects. */
    private final Map<BlockPos, BlockState> invalidated = new java.util.LinkedHashMap<>();
    /** How many repair passes one cell was given; the first cell past the bound ends the build with its name. */
    private final Map<BlockPos, Integer> verifyRepairs = new HashMap<>();
    /** How many cells the last pass rebuilt, for the result line and the debug view. */
    private int verifyRepairCount;
    /** How many cells the current pass has read, so the debug line can show the slice's progress. */
    private int verifyScanned;
    /** Whether a repair is being placed, so a pass that ends without progress can name the cell it could not fix. */
    private boolean verifyingRepair;
    /** The single foundation cell a repair pass rebuilds; null outside one. */
    private Placement.PlacedSpec foundationRepair;

    private List<BlockSpec> order = List.of();
    private int total;
    private int done;
    private int nextNotice = PROGRESS_STEP;
    private int placedCount;
    private int foundationCount;

    /** Temporary support and pillar blocks; null until the check starts. */
    private Scaffold scaffold;

    /** The natural blocks standing on the site, cleared before the foundation or the first plan block. */
    private final BuildSiteClearing clearing = new BuildSiteClearing();

    private List<Placement.PlacedSpec> foundation = List.of();
    private int foundationIndex;

    private List<BlockSpec> queue = List.of();
    private int cursor;
    private List<BlockSpec> deferred = new ArrayList<>();
    /** Temporary-support cells already tried for a deferred block, so one refusal is not retried every pass. */
    private final Set<BlockPos> triedSupports = new HashSet<>();
    /** Whether the current pass placed at least one block; a pass that places nothing is the last. */
    private boolean passProgress;

    private enum Column {
        ALIGNED,
        WALKING,
        NONE
    }

    private final MoveHelper pillarMover = new MoveHelper(1.0, 0.3, false);
    private final MoveHelper asideMover = new MoveHelper(1.0, 0.3, false);
    private BlockPos asideTarget;
    private Integer pillarTargetY;
    private Approach approach;
    private BlockSpec current;
    private Placement.PlacedSpec currentPlaced;
    private BlockPos currentPos;

    /** Cells this build may treat as its own: the adopted scaffold plus the owner's placement ledger in the site. */
    private Set<BlockPos> ownedCells = Set.of();
    /** Blueprint cells this run placed, so ownership is known before the ledger's next write. */
    private final Set<BlockPos> ownPlaced = new HashSet<>();
    /** Stances that were free but could not be reached; never tried again for this build. */
    private final Set<BlockPos> rejectedStances = new HashSet<>();
    /** Bounded attempts per cell, shared by stance, entity and support recovery. */
    private final Map<BlockPos, Integer> attempts = new HashMap<>();
    /** The stance chosen for the current column; kept while it still serves the next cell. */
    private BlockPos stance;

    private BlockPos waitCell;
    private int waitTicks;
    private int selfRecoveries;
    /** The last typed refusal, for {@link #debugStatus()} and the result summary. */
    private PlacementRefusal refusal;
    /** The own block currently being taken back, if any. */
    private BlockBreaker takeBack;
    /** Whether the build finished well; a stop after a success must not leave a resume record. */
    private boolean succeeded;

    public BuildTask(Blueprint blueprint, BlockPos origin, Rotation rotation, boolean clearSite) {
        this(blueprint, origin, rotation, clearSite, false);
    }

    public BuildTask(Blueprint blueprint, BlockPos origin, Rotation rotation, boolean clearSite, boolean gather) {
        this(blueprint, origin, rotation, clearSite, gather, DEFAULT_OBTAIN);
    }

    /** Builds only the selected parts; an empty set builds the whole blueprint. */
    public BuildTask(
            Blueprint blueprint,
            BlockPos origin,
            Rotation rotation,
            boolean clearSite,
            boolean gather,
            Set<PartKind> parts) {
        this(blueprint, origin, rotation, clearSite, gather, DEFAULT_OBTAIN, newId(), List.of(), parts);
    }

    /** The full constructor, for tests that need tighter obtain limits through their own factory. */
    public BuildTask(
            Blueprint blueprint,
            BlockPos origin,
            Rotation rotation,
            boolean clearSite,
            boolean gather,
            ObtainFactory obtainFactory) {
        this(blueprint, origin, rotation, clearSite, gather, obtainFactory, newId(), List.of(), Set.of());
    }

    /** Builds only selected parts while obtaining missing materials through the injected feature boundary. */
    public BuildTask(
            Blueprint blueprint,
            BlockPos origin,
            Rotation rotation,
            boolean clearSite,
            boolean gather,
            ObtainFactory obtainFactory,
            Set<PartKind> parts) {
        this(blueprint, origin, rotation, clearSite, gather, obtainFactory, newId(), List.of(), parts);
    }

    private BuildTask(
            Blueprint blueprint,
            BlockPos origin,
            Rotation rotation,
            boolean clearSite,
            boolean gather,
            ObtainFactory obtainFactory,
            String id,
            List<BlockPos> adoptedScaffold,
            Set<PartKind> parts) {
        this.blueprint = blueprint;
        this.buildPlan = blueprint;
        this.parts = parts == null ? Set.of() : Set.copyOf(parts);
        this.origin = origin;
        this.rotation = rotation;
        this.clearSite = clearSite;
        this.gather = gather;
        this.obtainFactory = obtainFactory;
        this.tickLimit = blueprint.blocks().size() * 60 + 12_000;
        this.id = id;
        this.adoptedScaffold = List.copyOf(adoptedScaffold);
    }

    /** Resumes a partial build, keeping the parts it was asked for. */
    public static BuildTask resume(
            Blueprint blueprint,
            BlockPos origin,
            Rotation rotation,
            boolean clearSite,
            boolean gather,
            List<BlockPos> scaffold,
            String id,
            Set<PartKind> parts) {
        return resume(blueprint, origin, rotation, clearSite, gather, scaffold, id, parts, DEFAULT_OBTAIN);
    }

    /** Resumes a partial build with the app-composed factory for obtaining missing materials. */
    public static BuildTask resume(
            Blueprint blueprint,
            BlockPos origin,
            Rotation rotation,
            boolean clearSite,
            boolean gather,
            List<BlockPos> scaffold,
            String id,
            Set<PartKind> parts,
            ObtainFactory obtainFactory) {
        return new BuildTask(blueprint, origin, rotation, clearSite, gather, obtainFactory, id, scaffold, parts);
    }

    private static String partNames(Set<PartKind> parts) {
        return StructureParts.names(parts);
    }

    /** A fresh file id: a UUID without dashes, so it is a legal, unique file name. */
    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    @Override
    public String type() {
        return "build_structure";
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    /**
     * {@code <id>,<x>,<y>,<z>,<facing>,<clearSite>,<gather>[,<part>+<part>…]}. The blueprint and the scaffold live
     * in the in-progress file named by {@code <id>}, under the world's blueprint directory.
     */
    @Override
    public String saveData() {
        String data = id + "," + origin.getX() + "," + origin.getY() + "," + origin.getZ() + ","
                + Placement.facingFor(rotation).getSerializedName() + "," + clearSite + "," + gather;
        if (parts.isEmpty()) {
            return data;
        }
        StringBuilder text = new StringBuilder(data).append(',');
        boolean first = true;
        for (PartKind kind : PartKind.values()) {
            if (!parts.contains(kind)) {
                continue;
            }
            if (!first) {
                text.append('+');
            }
            text.append(kind.id());
            first = false;
        }
        return text.toString();
    }

    @Override
    public void start(TaskContext c) {
        dimension = c.level().dimension().identifier().toString();
    }

    /** Free time never builds over a place the owner already has; the footprint is boxed for any rotation. */
    private Place overlappingPlace(TaskContext c) {
        if (!c.autonomous() || !PlaceGuard.enabled(c)) {
            return null;
        }
        int side = Math.max(blueprint.width(), blueprint.depth());
        return PlaceGuard.overlapping(c, origin.offset(-side, 0, -side), origin.offset(side, blueprint.height(), side));
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        TaskStatus status;
        if (phase != Phase.CLEANUP && ++ticks > tickLimit) {
            status = fail(c, new PlacementRefusal.AttemptsExhausted(toPos(origin), "timed out", ticks), true);
        } else if (phase == Phase.CHECK && overlappingPlace(c) != null) {
            status = fail(c, protectedRefusal(toPos(origin), overlappingPlace(c)), true);
        } else {
            status = switch (phase) {
                case CHECK -> check(c);
                case SITE -> site(c);
                case TAKE -> take(c);
                case CLEAR -> clear(c);
                case FOUNDATION -> buildFoundation(c);
                case PLACE -> place(c);
                case CLEANUP -> cleanup(c);
                case VERIFY -> verify(c);
            };
        }
        if (status == TaskStatus.RUNNING) {
            syncInProgress(c);
        } else if (status == TaskStatus.SUCCESS) {
            succeeded = true;
            // The record is removed on the writer thread: a delete serialized behind any in-flight snapshot must not
            // hold the server tick, and the queue itself keeps a late snapshot from recreating the file.
            releaseInProgress(c);
        } else {
            // A failed build is resumable at its origin instead of being re-sited by the next tool call.
            TaskStatus released = releaseFailed(c);
            if (released != TaskStatus.RUNNING) {
                status = released;
            }
        }
        return status;
    }

    private TaskStatus check(TaskContext c) {
        ServerLevel level = c.level();
        scaffold = new Scaffold(c.companion());
        scaffold.adopt(adoptedScaffold);
        structure = StructureParts.analyse(blueprint);
        buildPlan = parts.isEmpty()
                ? blueprint
                : new Blueprint(
                        blueprint.name(),
                        blueprint.width(),
                        blueprint.height(),
                        blueprint.depth(),
                        structure.cells(parts));
        if (!parts.isEmpty() && buildPlan.blocks().isEmpty()) {
            return reject(c, "the blueprint has no " + partNames(parts) + "; omit parts to build all of it");
        }
        parseCache = new Placement.StateCache();
        placed = Placement.at(buildPlan, origin, rotation, parseCache);
        ownedCells = ownership(c);
        // Every cell of the blueprint is off-limits to the scaffold, including the parts this run does not build.
        plannedCells = plannedCells(
                parts.isEmpty()
                        ? placed.specs()
                        : Placement.at(blueprint, origin, rotation, parseCache).specs());
        stagedSite = new Site.Staged(level, placed, c.companion(), clearSite, ownedCells::contains);
        phase = Phase.SITE;
        return TaskStatus.RUNNING;
    }

    /**
     * Reads the site in bounded slices, then decides. One pass answers both questions the preflight used to ask with
     * two scans: which cells obstruct the site, and which planned cells still hold the wrong block. A resumed build
     * only asks for the material of those cells, so it neither reserves what is already placed nor counts it twice.
     */
    private TaskStatus site(TaskContext c) {
        stagedSite.step(PREFLIGHT_CELLS_PER_TICK);
        if (!stagedSite.done()) {
            return TaskStatus.RUNNING;
        }
        site = stagedSite.report();
        remainingSpecs = stagedSite.remaining();
        // The foundation is needed to know how much dirt or cobblestone the blueprint needs, even when the site
        // check found a problem; the problem itself is reported below, after the height check as before.
        String materialError = null;
        try {
            scaffold.reserve(Materials.needed(remainingSpecs, site.foundation()));
        } catch (IllegalArgumentException e) {
            materialError = e.getMessage();
        }
        PlacementRefusal unreachable = unreachable(c, remainingSpecs);
        if (unreachable != null) {
            return fail(c, unreachable, true);
        }
        if (!site.refusals().isEmpty()) {
            return failAll(c, site.refusals());
        }
        if (materialError != null) {
            return fail(c, new PlacementRefusal.OutOfMaterial(toPos(origin), "scaffold", materialError, 0), true);
        }
        clearing.plan(site.toClear());
        foundation = site.foundation().stream()
                .sorted(Comparator.comparingInt(spec -> spec.pos().getY()))
                .toList();
        order = BuildOrder.order(
                buildPlan,
                supportLookup()::get,
                c.companion().blockPosition().getX(),
                c.companion().blockPosition().getZ(),
                bodyCells(c.companion()));
        queue = order;
        total = order.size();
        phase = Phase.TAKE;
        stagedSite = null;
        // The first checkpoint reuses the scan: another pass over the footprint here would only repeat it.
        writeInProgressFromScan(c, remainingSpecs);
        // The scaffold a resumed build found is already on disk; no further snapshot is offered before this one.
        inProgressStarted = true;
        return TaskStatus.RUNNING;
    }

    /** The specs the world does not already hold; a resumed build only has to work on these. */
    private List<Placement.PlacedSpec> remaining(ServerLevel level) {
        List<Placement.PlacedSpec> remaining = new ArrayList<>(placed.specs().size());
        for (Placement.PlacedSpec spec : placed.specs()) {
            if (!level.getBlockState(spec.pos()).equals(spec.wanted())) {
                remaining.add(spec);
            }
        }
        return remaining;
    }

    /**
     * What each planned block needs first, mapped back from world cells to blueprint cells: the orderer asks this
     * for every spec and places a support before the blocks that use it. {@link SupportNeeds} owns the vanilla rules;
     * a state whose family is unknown answers no dependency and keeps the runtime deferral.
     */
    private Map<BlockSpec, BuildOrder.Support> supportLookup() {
        Map<BlockPos, BlockSpec> byWorld = new HashMap<>();
        for (BlockSpec spec : buildPlan.blocks()) {
            byWorld.put(worldPos(spec), spec);
        }
        Placement.StateCache states = states();
        Map<BlockSpec, BuildOrder.Support> lookup = new HashMap<>();
        for (BlockSpec spec : buildPlan.blocks()) {
            BlockPos pos = worldPos(spec);
            BlockState wanted = states.parse(spec.state()).rotate(rotation);
            BlockPos support = SupportNeeds.supportOf(wanted, pos);
            if (support == null) {
                lookup.put(spec, BuildOrder.Support.NONE);
                continue;
            }
            BlockSpec cell = byWorld.get(support);
            lookup.put(
                    spec,
                    cell == null || states.parse(cell.state()).isAir()
                            ? BuildOrder.Support.needed()
                            : BuildOrder.Support.on(cell));
        }
        return lookup;
    }

    private BlockPos worldPos(BlockSpec spec) {
        return origin.offset(Placement.rotate(
                new BlockPos(spec.x(), spec.y(), spec.z()), rotation, blueprint.width(), blueprint.depth()));
    }

    /** The state parse cache of this build; created on demand so a helper called before CHECK still works. */
    private Placement.StateCache states() {
        if (parseCache == null) {
            parseCache = new Placement.StateCache();
        }
        return parseCache;
    }

    /** The cells the blueprint fills with a block, which a support block must never occupy. */
    private static Set<BlockPos> plannedCells(List<Placement.PlacedSpec> specs) {
        Set<BlockPos> cells = new HashSet<>();
        for (Placement.PlacedSpec spec : specs) {
            if (!spec.wanted().isAir()) {
                cells.add(spec.pos());
            }
        }
        return Set.copyOf(cells);
    }

    /**
     * The first block too high to place from any standing ground below it, or null. When the companion carries dirt
     * or cobblestone the blueprint does not need, it can build a scaffold pillar instead, so the height is checked
     * while building. Material the blueprint needs is not scaffolding: a tower with an exact supply must be refused
     * here rather than starved of its own walls.
     */
    private PlacementRefusal unreachable(TaskContext c, List<Placement.PlacedSpec> remaining) {
        if (c.canUseCreativeAction(CreativeAction.FLIGHT)) {
            return null;
        }
        if (scaffold.canScaffold(c)) {
            return null;
        }
        BlockPos pos = Reach.firstOutOfReach(c.level(), remaining, origin);
        if (pos == null) {
            return null;
        }
        return new PlacementRefusal.OutOfReach(
                toPos(pos), "build height limit without scaffolding is " + Reach.HEIGHT + " above standing ground", 0);
    }

    /**
     * Tries storage for every missing material first, then, when gathering is allowed, obtains what storage could not
     * supply one material at a time for exactly the missing count. Anything that fails here fails the build before the
     * site is cleared or a block is placed, so a failed gather leaves the world untouched.
     */
    private TaskStatus take(TaskContext c) {
        return supply.tick(c);
    }

    private TaskStatus clear(TaskContext c) {
        if (clearing.tick(c) == BuildSiteClearing.Outcome.DONE) {
            phase = foundation.isEmpty() ? Phase.PLACE : Phase.FOUNDATION;
        }
        return TaskStatus.RUNNING;
    }

    private TaskStatus buildFoundation(TaskContext c) {
        while (foundationIndex < foundation.size()) {
            Placement.PlacedSpec spec = foundation.get(foundationIndex);
            BlockState world = c.level().getBlockState(spec.pos());
            if (world.equals(spec.wanted())) {
                foundationIndex++;
                foundationCount++;
                continue;
            }
            if (approach == null) {
                approach = new Approach(List.of(spec.pos()), false, plannedCells);
            }
            switch (approach.tick(c)) {
                case MOVING -> {
                    return TaskStatus.RUNNING;
                }
                case UNREACHABLE -> {
                    return fail(
                            c,
                            new PlacementRefusal.OutOfReach(toPos(spec.pos()), "foundation", attempt(spec.pos())),
                            false);
                }
                case IN_REACH -> {}
            }
            Optional<PlaceSpot.Spot> spot = spot(c.level(), spec.pos(), spec.wanted());
            if (spot.isEmpty()) {
                return fail(
                        c,
                        new PlacementRefusal.NoFace(
                                toPos(spec.pos()), describeState(spec.wanted()), "", attempt(spec.pos())),
                        false);
            }
            if (!c.companion().placement().ready()) {
                return TaskStatus.RUNNING;
            }
            CreativeItemLease lease = takeOne(c, spec.wanted());
            if (lease == null) {
                return fail(
                        c,
                        new PlacementRefusal.OutOfMaterial(
                                toPos(spec.pos()),
                                itemId(Materials.itemFor(spec.wanted())),
                                "foundation",
                                attempt(spec.pos())),
                        false);
            }
            lease.place(c.companion().hands(), spot.get().against(), spot.get().face());
            BlockState after = c.level().getBlockState(spec.pos());
            if (after.getBlock() == spec.wanted().getBlock()) {
                Parts.Outcome repaired = Parts.reconcile(c.level(), spec.pos(), spec.wanted(), Parts.guarding(c));
                if (!repaired.done()) {
                    ownPlaced.addAll(repaired.changed());
                    return fail(c, repaired.refused().reason(), false);
                }
                ownPlaced.add(spec.pos());
                built(spec.pos(), spec.wanted());
                if (!verifyingRepair) {
                    foundationCount++;
                }
                foundationIndex++;
                approach = null;
                return TaskStatus.RUNNING;
            }
            return fail(
                    c,
                    new PlacementRefusal.Rejected(
                            toPos(spec.pos()), describeState(spec.wanted()), blockId(after), attempt(spec.pos())),
                    false);
        }
        if (verifyingRepair && foundationRepair != null) {
            // The one cell the last pass found missing is back: the pass re-reads the whole footprint against it.
            foundationIndex = foundation.size();
            return repaired(c);
        }
        phase = Phase.PLACE;
        return TaskStatus.RUNNING;
    }

    private TaskStatus place(TaskContext c) {
        ServerLevel level = c.level();
        // Finish jump/place before reevaluating reach or moving to another column.
        if (pillarTargetY != null) {
            switch (scaffold.pillarTo(c, pillarTargetY)) {
                case CLIMBING -> {
                    return TaskStatus.RUNNING;
                }
                case FAILED -> {
                    BlockPos cell = currentPos != null ? currentPos : origin;
                    pillarTargetY = null;
                    if (scaffold.outOfMaterial()) {
                        return fail(
                                c,
                                new PlacementRefusal.OutOfMaterial(
                                        toPos(cell), "dirt or cobblestone", scaffold.failure(), attempt(cell)),
                                false);
                    }
                    return fail(
                            c,
                            new PlacementRefusal.OutOfReach(
                                    toPos(cell), "scaffold: " + scaffold.failure(), attempt(cell)),
                            false);
                }
                case READY -> pillarTargetY = null;
            }
        }
        while (true) {
            if (current == null) {
                BlockSpec next = nextSpec();
                if (next == null) {
                    if (!deferred.isEmpty() && passProgress) {
                        queue = deferred;
                        deferred = new ArrayList<>();
                        cursor = 0;
                        passProgress = false;
                        continue;
                    }
                    if (!deferred.isEmpty()) {
                        return supportStuck(c);
                    }
                    return verifyingRepair ? repaired(c) : finish(c);
                }
                current = next;
                currentPlaced = specOf(current);
                currentPos = currentPlaced.pos();
            }
            Placement.PlacedSpec wanted = currentPlaced;
            BlockState world = level.getBlockState(currentPos);
            if (wanted.wanted().isAir()) {
                clearCurrent(c);
                advance(c);
                continue;
            }
            if (world.equals(wanted.wanted())) {
                // An equal cell is not a finished pair: a resumed or interrupted build can hold one half only.
                if (Parts.isPair(wanted.wanted()) && !Parts.isComplete(level, currentPos, wanted.wanted())) {
                    Parts.Outcome repaired = Parts.reconcile(level, currentPos, wanted.wanted(), Parts.guarding(c));
                    ownPlaced.addAll(repaired.changed());
                    if (!repaired.done()) {
                        return fail(c, repaired.refused().reason(), false);
                    }
                    ownPlaced.add(currentPos);
                    built(currentPos, wanted.wanted());
                }
                clearCurrent(c);
                advance(c);
                continue;
            }
            // Our own block in another state: fixing the state is cheaper and safer than breaking our own work.
            if (ownsCell(currentPos) && world.getBlock() == wanted.wanted().getBlock()) {
                Parts.Outcome repaired = Parts.reconcile(level, currentPos, wanted.wanted(), Parts.guarding(c));
                ownPlaced.addAll(repaired.changed());
                if (!repaired.done()) {
                    return fail(c, repaired.refused().reason(), false);
                }
                ownPlaced.add(currentPos);
                built(currentPos, wanted.wanted());
                placedCount++;
                clearCurrent(c);
                advance(c);
                continue;
            }
            // An adopted or temporary support underfoot needs the safe scaffold descent, not an ordinary break.
            if (scaffold.placed().contains(currentPos)
                    && c.companion().blockPosition().below().equals(currentPos)
                    && scaffold.descendTo(c, currentPos.getY()) == Scaffold.State.CLIMBING) {
                return TaskStatus.RUNNING;
            }
            // Our own block that is not the planned one: take it back before filling the cell.
            if (ownsCell(currentPos) && !world.isAir() && !world.canBeReplaced()) {
                if (takeBack == null) {
                    takeBack = new BlockBreaker(currentPos, state -> ownsCell(currentPos), false, true);
                }
                switch (takeBack.tick(c)) {
                    case WORKING -> {
                        return TaskStatus.RUNNING;
                    }
                    case BROKEN -> {
                        c.placedService().forget(c.companion(), currentPos);
                        ownedCells.remove(currentPos);
                        ownPlaced.remove(currentPos);
                        takeBack = null;
                        selfRecoveries++;
                        return TaskStatus.RUNNING;
                    }
                    case GONE -> {
                        ownedCells.remove(currentPos);
                        takeBack = null;
                        return TaskStatus.RUNNING;
                    }
                    default -> {
                        takeBack = null;
                        return fail(
                                c,
                                new PlacementRefusal.OwnBlock(
                                        toPos(currentPos), blockId(world), false, attempt(currentPos)),
                                false);
                    }
                }
            }
            PlacementRefusal blocked = classify(level, currentPos, wanted.wanted());
            if (blocked != null) {
                return fail(c, blocked, false);
            }
            LivingEntity other = otherEntityAt(c, currentPos);
            if (other != null && !standsIn(c.companion(), currentPos)) {
                int n = attempt(currentPos);
                if (n <= MAX_ENTITY_ATTEMPTS) {
                    deferCurrent(c);
                    continue;
                }
                return fail(c, new PlacementRefusal.OtherEntity(toPos(currentPos), entityId(other), n), false);
            }
            if (asideTarget != null || standsIn(c.companion(), currentPos)) {
                return stepAside(c, currentPos);
            }
            if (!inReach(c.companion(), currentPos)) {
                if (c.canUseCreativeAction(CreativeAction.FLIGHT)) {
                    if (approach == null) {
                        approach = new Approach(List.of(currentPos), false, plannedCells);
                    }
                    Approach.State state = approach.tick(c);
                    if (state == Approach.State.MOVING) {
                        return TaskStatus.RUNNING;
                    }
                    approach = null;
                    if (state == Approach.State.IN_REACH && inReach(c.companion(), currentPos)) {
                        continue;
                    }
                    return fail(
                            c,
                            new PlacementRefusal.OutOfReach(toPos(currentPos), "flight", attempt(currentPos)),
                            false);
                }
                int stanceFeetY = currentPos.getY() - 2;
                if (c.companion().blockPosition().getY() > stanceFeetY && scaffold.standingOnScaffold()) {
                    // The companion climbed too high for this cell: take its own column down instead of failing.
                    switch (scaffold.descendTo(c, stanceFeetY)) {
                        case CLIMBING -> {
                            return TaskStatus.RUNNING;
                        }
                        case READY -> {
                            continue;
                        }
                        case FAILED -> {
                            // Fall through: walking or climbing may still bring the cell within reach.
                        }
                    }
                }
                int feetY = pillarFeetY(c.companion(), currentPos);
                if (feetY < 0) {
                    if (approach == null) {
                        approach = new Approach(currentPos);
                    }
                    Approach.State state = approach.tick(c);
                    if (state == Approach.State.MOVING) {
                        return TaskStatus.RUNNING;
                    }
                    approach = null;
                    if (state == Approach.State.IN_REACH && inReach(c.companion(), currentPos)) {
                        continue;
                    }
                }
                if (pillarColumn(c, currentPos) == Column.WALKING) {
                    return TaskStatus.RUNNING;
                }
                feetY = pillarFeetY(c.companion(), currentPos);
                if (feetY < 0) {
                    return fail(
                            c,
                            new PlacementRefusal.OutOfReach(toPos(currentPos), "no route", attempt(currentPos)),
                            false);
                }
                pillarTargetY = feetY;
                return TaskStatus.RUNNING;
            }
            c.companion().getNavigation().stop();
            if (!c.companion().hands().canInteract(currentPos)) {
                return fail(
                        c,
                        new PlacementRefusal.Protected(toPos(currentPos), "", "", 0, 0, 0, attempt(currentPos)),
                        false);
            }
            Place protectedPlace = PlaceGuard.protecting(c, currentPos);
            if (protectedPlace != null) {
                return fail(c, protectedRefusal(toPos(currentPos), protectedPlace), false);
            }
            Optional<PlaceSpot.Spot> spot = spot(level, currentPos, wanted.wanted());
            if (spot.isEmpty()) {
                // A block without a neighbour waits to the end of the queue: a neighbour placed later in the same
                // layer is better than scaffold material, and support is only placed once nothing else can help.
                deferCurrent(c);
                continue;
            }
            if (!c.companion().placement().ready()) {
                // A player places one block every few ticks; the spot, the reach and the protection checks above stay.
                return TaskStatus.RUNNING;
            }
            CreativeItemLease lease = takeOne(c, wanted.wanted());
            if (lease == null) {
                return fail(
                        c,
                        new PlacementRefusal.OutOfMaterial(
                                toPos(currentPos), itemId(Materials.itemFor(wanted.wanted())), "", attempt(currentPos)),
                        false);
            }
            lease.place(c.companion().hands(), spot.get().against(), spot.get().face());
            BlockState after = level.getBlockState(currentPos);
            if (after.getBlock() == wanted.wanted().getBlock()) {
                Parts.Outcome repaired = Parts.reconcile(level, currentPos, wanted.wanted(), Parts.guarding(c));
                ownPlaced.addAll(repaired.changed());
                if (!repaired.done()) {
                    return fail(c, repaired.refused().reason(), false);
                }
                ownPlaced.add(currentPos);
                built(currentPos, wanted.wanted());
                placedCount++;
                passProgress = true;
                clearCurrent(c);
                advance(c);
                return TaskStatus.RUNNING;
            }
            return fail(
                    c,
                    new PlacementRefusal.Rejected(
                            toPos(currentPos), describeState(wanted.wanted()), blockId(after), attempt(currentPos)),
                    false);
        }
    }

    /**
     * What to do with the first block that still has no face after every other block had its chance. A block whose
     * state needs a solid neighbour to survive ({@link SupportNeeds}) can only be built on that cell: a temporary
     * support would be removed again and the block would drop, so the task names the missing cell instead. A block
     * that stands on its own is missing a face to click, not a support: one temporary block goes on the free
     * neighbour with the most open sides, the block is placed against it, and the scaffold is removed at the end.
     * A cell the blueprint fills itself, or one taken by a foreign block, is never used for support.
     */
    private TaskStatus supportStuck(TaskContext c) {
        Placement.PlacedSpec spec = specOf(deferred.get(0));
        BlockPos pos = spec.pos();
        LivingEntity entity = otherEntityAt(c, pos);
        if (entity != null) {
            if (waitTicks < ENTITY_WAIT_TICKS) {
                waitTicks++;
                return TaskStatus.RUNNING;
            }
            waitTicks = 0;
            int n = attempt(pos);
            if (n <= MAX_ENTITY_ATTEMPTS) {
                retryDeferredPass();
                return TaskStatus.RUNNING;
            }
            return fail(c, new PlacementRefusal.OtherEntity(toPos(pos), entityId(entity), n), false);
        }
        if (standsIn(c.companion(), pos)) {
            int n = attempt(pos);
            if (n <= MAX_SELF_ATTEMPTS) {
                retryDeferredPass();
                return TaskStatus.RUNNING;
            }
            return fail(c, new PlacementRefusal.SelfBody(toPos(pos), n), false);
        }
        BlockPos needed = SupportNeeds.supportOf(spec.wanted(), pos);
        if (needed != null) {
            return fail(
                    c,
                    new PlacementRefusal.NoSupport(
                            toPos(pos), toPos(needed), plannedCells.contains(needed), attempt(pos)),
                    false);
        }
        if (spot(c.level(), pos, spec.wanted()).isPresent()) {
            // The obstacle moved or the neighbouring block arrived while this cell waited.
            retryDeferredPass();
            return TaskStatus.RUNNING;
        }
        if (!c.companion().placement().ready()) {
            return TaskStatus.RUNNING;
        }
        String refused = "";
        for (BlockPos cell : supportCells(c.level(), pos)) {
            if (!triedSupports.add(cell)) {
                continue;
            }
            if (plannedCells.contains(cell) || classify(c.level(), cell, spec.wanted()) != null) {
                refused = coords(cell);
                continue;
            }
            if (!scaffold.support(c, cell, pos)) {
                if (scaffold.outOfMaterial()) {
                    return fail(
                            c,
                            new PlacementRefusal.OutOfMaterial(
                                    toPos(pos), "dirt or cobblestone", scaffold.failure(), attempt(pos)),
                            false);
                }
                refused = coords(cell);
                continue;
            }
            if (spot(c.level(), pos, spec.wanted()).isEmpty()) {
                continue;
            }
            retryDeferredPass();
            return TaskStatus.RUNNING;
        }
        return fail(
                c,
                new PlacementRefusal.NoFace(
                        toPos(pos),
                        describeState(spec.wanted()),
                        refused.isEmpty() ? "" : "a temporary support at " + refused + " was refused",
                        attempt(pos)),
                false);
    }

    /** Starts another pass over the deferred cells, so a bounded retry can place what waited. */
    private void retryDeferredPass() {
        queue = deferred;
        deferred = new ArrayList<>();
        cursor = 0;
        passProgress = false;
    }

    /**
     * Cells beside {@code pos} that may take a temporary support, the most open first so a block is built where it
     * has the most room. A cell is only usable when a scaffold block can itself be placed there, which needs a face
     * to click; below comes first on a tie, as it did when the support was always {@code pos.below()}.
     */
    private static List<BlockPos> supportCells(ServerLevel level, BlockPos pos) {
        List<BlockPos> cells = new ArrayList<>(SUPPORT_SIDES.length);
        for (Direction side : SUPPORT_SIDES) {
            BlockPos cell = pos.relative(side);
            BlockState there = level.getBlockState(cell);
            if (!there.canBeReplaced() || !there.getFluidState().isEmpty()) {
                continue;
            }
            if (PlaceSpot.spotAt(level, cell).isEmpty()) {
                continue;
            }
            cells.add(cell);
        }
        cells.sort(Comparator.comparingInt((BlockPos cell) -> -openSides(level, cell)));
        return cells;
    }

    /** How many of the six sides of {@code cell} are free: the most open neighbour is the easiest to build on. */
    private static int openSides(ServerLevel level, BlockPos cell) {
        int open = 0;
        for (Direction side : Direction.values()) {
            BlockState there = level.getBlockState(cell.relative(side));
            if (there.canBeReplaced() && there.getFluidState().isEmpty()) {
                open++;
            }
        }
        return open;
    }

    /**
     * The feet height a pillar must reach before {@code pos} is in reach, or -1 when the companion should walk
     * closer instead. The feet go two blocks below the target so the companion's head clears the cell it fills.
     */
    private int pillarFeetY(CompanionEntity companion, BlockPos pos) {
        int feetY = pos.getY() - 2;
        if (feetY <= companion.blockPosition().getY()) {
            return -1;
        }
        if (horizontalDistance(companion, pos) > SCAFFOLD_RANGE) {
            return -1;
        }
        return feetY;
    }

    private static boolean inReach(CompanionEntity companion, BlockPos pos) {
        return companion.getEyePosition().distanceTo(Vec3.atCenterOf(pos)) <= Approach.REACH;
    }

    private static double horizontalDistance(CompanionEntity companion, BlockPos pos) {
        double dx = companion.getX() - (pos.getX() + 0.5);
        double dz = companion.getZ() - (pos.getZ() + 0.5);
        return Math.sqrt(dx * dx + dz * dz);
    }

    /**
     * Steps the companion into a reproducible column for the pillar: the first free standing column beside the
     * target in a fixed order, rather than wherever pathfinding happened to leave it. Does nothing when no such
     * column is free, so the companion climbs where it stands.
     */
    private Column pillarColumn(TaskContext c, BlockPos target) {
        CompanionEntity companion = c.companion();
        int feetY = target.getY() - 2;
        BlockPos base = companion.blockPosition();
        if (feetY <= base.getY()) {
            return Column.ALIGNED;
        }
        for (Direction side : PILLAR_SIDES) {
            BlockPos column =
                    new BlockPos(target.getX() + side.getStepX(), base.getY(), target.getZ() + side.getStepZ());
            if (!freeStanding(c.level(), column) || !columnFree(c.level(), column, feetY)) {
                continue;
            }
            return switch (pillarMover.tick(c, Vec3.atBottomCenterOf(column))) {
                case ARRIVED -> {
                    pillarMover.reset(c);
                    yield Column.ALIGNED;
                }
                case STUCK -> {
                    pillarMover.reset(c);
                    yield Column.NONE;
                }
                default -> Column.WALKING;
            };
        }
        return Column.NONE;
    }

    /**
     * Whether every cell a pillar would climb through from {@code base} up to the feet height is free and none of
     * them is a blueprint cell the build has yet to fill: a pillar raised through one would leave the companion
     * standing where a block has to go.
     */
    private boolean columnFree(ServerLevel level, BlockPos base, int feetY) {
        for (int y = base.getY() + 1; y <= feetY + 1; y++) {
            BlockPos pos = new BlockPos(base.getX(), y, base.getZ());
            if (plannedCells.contains(pos) || !level.getBlockState(pos).canBeReplaced()) {
                return false;
            }
        }
        return true;
    }

    private BlockSpec nextSpec() {
        return cursor < queue.size() ? queue.get(cursor++) : null;
    }

    private Placement.PlacedSpec specOf(BlockSpec spec) {
        BlockPos pos = origin.offset(Placement.rotate(
                new BlockPos(spec.x(), spec.y(), spec.z()), rotation, blueprint.width(), blueprint.depth()));
        BlockState wanted = Placement.parseState(spec.state()).rotate(rotation);
        return new Placement.PlacedSpec(pos, wanted);
    }

    /** A spot for pos: a full support face first, then any placed block that can be clicked. */
    private static Optional<PlaceSpot.Spot> spot(ServerLevel level, BlockPos pos, BlockState wanted) {
        BlockPos support = SupportNeeds.supportOf(wanted, pos);
        if (support != null) {
            // A wall torch clicked against the floor becomes a standing torch; only the cell it survives on is right.
            if (!wanted.canSurvive(level, pos)) {
                return Optional.empty();
            }
            Direction face = faceBetween(support, pos);
            return face == null ? Optional.empty() : Optional.of(new PlaceSpot.Spot(pos, support, face));
        }
        Optional<PlaceSpot.Spot> strict = PlaceSpot.spotAt(level, pos);
        return strict.isPresent() ? strict : PlaceSpot.standingSpotAt(level, pos);
    }

    private static Direction faceBetween(BlockPos from, BlockPos to) {
        int dx = Integer.signum(to.getX() - from.getX());
        int dy = Integer.signum(to.getY() - from.getY());
        int dz = Integer.signum(to.getZ() - from.getZ());
        if (dx != 0) {
            return dx > 0 ? Direction.EAST : Direction.WEST;
        }
        if (dy != 0) {
            return dy > 0 ? Direction.UP : Direction.DOWN;
        }
        if (dz != 0) {
            return dz > 0 ? Direction.SOUTH : Direction.NORTH;
        }
        return null;
    }

    /** The typed cause when the cell is not clearable, or null when it can be filled. */
    private PlacementRefusal classify(ServerLevel level, BlockPos pos, BlockState wanted) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()
                || state.canBeReplaced()
                || !state.getFluidState().isEmpty()
                || state.equals(wanted)
                || state.getBlock() == wanted.getBlock()
                || Site.isNatural(state)) {
            return null;
        }
        int n = attempts.getOrDefault(pos, 0);
        return ownsCell(pos)
                ? new PlacementRefusal.OwnBlock(toPos(pos), blockId(state), false, n)
                : new PlacementRefusal.ForeignBlock(toPos(pos), blockId(state), n);
    }

    /** Whether the companion's body overlaps pos, which makes vanilla refuse the placement. */
    private static boolean standsIn(CompanionEntity companion, BlockPos pos) {
        return companion.getBoundingBox().intersects(new AABB(pos));
    }

    /**
     * Moves the companion out of a block it is about to fill. The stance is chosen once from a deterministic order
     * and kept while it serves the next cell; a candidate the mover cannot reach is rejected and the next one tried.
     * Only the bounded attempt budget turns this into a failure, and a failure names the cell.
     */
    private TaskStatus stepAside(TaskContext c, BlockPos pos) {
        CompanionEntity companion = c.companion();
        if (asideTarget == null) {
            if (!standsIn(companion, pos)) {
                return TaskStatus.RUNNING;
            }
            BlockPos candidate = nextStance(c, pos);
            if (candidate == null) {
                return deferOrNameSelf(c, pos);
            }
            asideTarget = candidate;
            if (approach != null) {
                approach.stop(c);
                approach = null;
            }
        }
        MoveHelper.State state = asideMover.tick(c, Vec3.atBottomCenterOf(asideTarget));
        if (state == MoveHelper.State.MOVING) {
            return TaskStatus.RUNNING;
        }
        if (state == MoveHelper.State.ARRIVED) {
            asideMover.stopAtDestination(c);
            BlockPos reached = asideTarget;
            asideTarget = null;
            if (standsIn(companion, pos)) {
                rejectedStances.add(reached);
                return deferOrNameSelf(c, pos);
            }
            stance = companion.blockPosition();
            selfRecoveries++;
            return TaskStatus.RUNNING;
        }
        asideMover.reset(c);
        rejectedStances.add(asideTarget);
        asideTarget = null;
        return deferOrNameSelf(c, pos);
    }

    /** Defers the current cell while attempts remain, otherwise names the companion's own body as the cause. */
    private TaskStatus deferOrNameSelf(TaskContext c, BlockPos pos) {
        int n = attempt(pos);
        if (n <= MAX_SELF_ATTEMPTS) {
            deferCurrent(c);
            return TaskStatus.RUNNING;
        }
        return fail(c, new PlacementRefusal.SelfBody(toPos(pos), n), false);
    }

    /** The stance to try next: the kept one when it still serves the cell, otherwise the first usable candidate. */
    private BlockPos nextStance(TaskContext c, BlockPos pos) {
        if (stance != null && stanceUsable(c, stance, pos)) {
            return stance;
        }
        stance = null;
        Pos target = toPos(pos);
        Pos feet = toPos(c.companion().blockPosition());
        for (Pos candidate : StanceOrder.candidates(target, feet, STANCE_RADIUS)) {
            BlockPos cell = new BlockPos(candidate.x(), candidate.y(), candidate.z());
            if (rejectedStances.contains(cell) || !stanceUsable(c, cell, pos)) {
                continue;
            }
            return cell;
        }
        if (!c.canUseCreativeAction(CreativeAction.FLIGHT)) {
            return null;
        }
        // A narrow shaft has no stance beside the target. One block up is within flight's arrival tolerance.
        BlockPos above = pos.above(2);
        return !rejectedStances.contains(above) && stanceUsable(c, above, pos) ? above : null;
    }

    /** Whether the companion can stand at {@code candidate} and still click the target from there. */
    private boolean stanceUsable(TaskContext c, BlockPos candidate, BlockPos target) {
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (!level.hasChunkAt(candidate)) {
            return false;
        }
        boolean flying = c.canUseCreativeAction(CreativeAction.FLIGHT);
        if (!flying && !freeStanding(level, candidate)) {
            return false;
        }
        AABB body =
                companion.getBoundingBox().move(Vec3.atBottomCenterOf(candidate).subtract(companion.position()));
        if (body.minY < level.getMinY() || body.maxY > level.getMaxY() + 1.0) {
            return false;
        }
        if (body.intersects(new AABB(target)) || !level.noCollision(companion, body)) {
            return false;
        }
        Vec3 eye = Vec3.atBottomCenterOf(candidate).add(0.0, companion.getEyeHeight(), 0.0);
        return eye.distanceTo(Vec3.atCenterOf(target)) <= Approach.REACH;
    }

    /** A living entity other than the companion in the cell, or null. Players count; only the builder is exempt. */
    private static LivingEntity otherEntityAt(TaskContext c, BlockPos pos) {
        ServerLevel level = c.level();
        if (!level.hasChunkAt(pos)) {
            return null;
        }
        for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, new AABB(pos))) {
            if (entity.isAlive() && entity != c.companion()) {
                return entity;
            }
        }
        return null;
    }

    private static String entityId(LivingEntity entity) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
    }

    private static boolean freeStanding(ServerLevel level, BlockPos pos) {
        return level.getBlockState(pos).isAir()
                && level.getBlockState(pos.above()).isAir()
                && level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP);
    }

    /** The cells the companion's body covers when the order is computed, so the build walks around it. */
    private static Set<Pos> bodyCells(CompanionEntity companion) {
        Set<Pos> cells = new HashSet<>();
        AABB box = companion.getBoundingBox();
        int minX = (int) Math.floor(box.minX);
        int maxX = (int) Math.floor(box.maxX - 1.0E-4);
        int minY = (int) Math.floor(box.minY);
        int maxY = (int) Math.floor(box.maxY - 1.0E-4);
        int minZ = (int) Math.floor(box.minZ);
        int maxZ = (int) Math.floor(box.maxZ - 1.0E-4);
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    cells.add(new Pos(x, y, z));
                }
            }
        }
        return cells;
    }

    /** The scaffold this build adopted, plus every ledger placement inside the site. */
    private Set<BlockPos> ownership(TaskContext c) {
        Set<BlockPos> owned = new HashSet<>(Site.ownedByCompanion(c.companion(), placed, c.placedService()));
        owned.addAll(scaffold.placed());
        return owned;
    }

    private boolean ownsCell(BlockPos pos) {
        return ownPlaced.contains(pos)
                || ownedCells.contains(pos)
                || (scaffold != null && scaffold.placed().contains(pos));
    }

    private int attempt(BlockPos pos) {
        return attempts.merge(pos, 1, Integer::sum);
    }

    private void clearCurrent(TaskContext c) {
        current = null;
        resetMovers(c);
        approach = null;
    }

    private void deferCurrent(TaskContext c) {
        if (current != null) {
            deferred.add(current);
        }
        clearCurrent(c);
    }

    private void resetMovers(TaskContext c) {
        pillarMover.reset(c);
        asideMover.reset(c);
        asideTarget = null;
    }

    private void advance(TaskContext c) {
        done++;
        int percent = total == 0 ? 100 : done * 100 / total;
        while (nextNotice <= PROGRESS_STEP * 3 && percent >= nextNotice) {
            c.routineNotice("You (the companion) are building " + blueprint.name() + ": " + nextNotice + "% (" + done
                    + "/" + total + " blocks)");
            nextNotice += PROGRESS_STEP;
        }
    }

    private TaskStatus finish(TaskContext c) {
        PlacementRefusal incomplete = incompletePair(c);
        if (incomplete != null) {
            return fail(c, incomplete, false);
        }
        String selected = parts.isEmpty() || structure == null ? "" : " (" + structure.describe(parts) + ")";
        summary = BuildReport.finished(
                blueprint.name(),
                coords(origin),
                Placement.facingFor(rotation).getSerializedName(),
                placedCount,
                selected,
                clearing.cleared(),
                foundationCount,
                selfRecoveries);
        // The result waits for the last pass: between the preflight and now a cell can have been broken by a player,
        // a fluid or a falling block, and a success that deletes the resume record must mean the build still stands.
        builtCells.keySet().removeIf(cell -> !plannedCells.contains(cell));
        return complete(c, TaskStatus.SUCCESS);
    }

    /** Remembers one cell this run filled, for the verification pass that releases the result. */
    private void built(BlockPos pos, BlockState wanted) {
        builtCells.put(pos, wanted);
    }

    /**
     * The first pair the world does not hold complete, so a door missing its upper half or a bed missing its partner
     * can never be reported as a finished placement. Read-only; only the cells this run built or adopted are asked.
     */
    private PlacementRefusal incompletePair(TaskContext c) {
        if (placed == null) {
            return null;
        }
        for (Placement.PlacedSpec spec : placed.specs()) {
            BlockState wanted = spec.wanted();
            if (!Parts.isPair(wanted) || !Parts.isPairSource(wanted)) {
                continue;
            }
            BlockPos pos = spec.pos();
            if (!Parts.isComplete(c.level(), pos, wanted)) {
                return new PlacementRefusal.Rejected(
                        toPos(pos),
                        describeState(wanted),
                        describeState(c.level().getBlockState(pos)),
                        0);
            }
        }
        return null;
    }

    /**
     * Ends the task, first removing any scaffold blocks it placed. The result is held back until they are gone, so
     * the summary can say whether the world is clean. A success is not released here either: the scaffold coming down
     * is itself a world change, so the result waits for the verification pass that re-reads what this run built.
     */
    private TaskStatus complete(TaskContext c, TaskStatus status) {
        pendingStatus = status;
        if (scaffold == null || scaffold.placed().isEmpty()) {
            return status == TaskStatus.SUCCESS ? startVerify() : status;
        }
        phase = Phase.CLEANUP;
        return TaskStatus.RUNNING;
    }

    /** From a finished placement to the last pass, or straight to the held result when a failure is being ended. */
    private TaskStatus startVerify() {
        if (pendingStatus != TaskStatus.SUCCESS) {
            return pendingStatus;
        }
        verifyOrder = List.copyOf(builtCells.keySet());
        verifyCursor = 0;
        verifyScanned = 0;
        verifyingRepair = false;
        foundationRepair = null;
        invalidated.clear();
        phase = Phase.VERIFY;
        return TaskStatus.RUNNING;
    }

    private TaskStatus cleanup(TaskContext c) {
        switch (scaffold.removeAll()) {
            case CLIMBING -> {
                return TaskStatus.RUNNING;
            }
            case READY -> {
                if (pendingStatus == TaskStatus.SUCCESS) {
                    summary += "; used " + scaffold.used() + " scaffold blocks (removed)";
                    return startVerify();
                }
                return pendingStatus;
            }
            case FAILED -> {
                // Leftover scaffolding is never part of a success: the build only counts as done once the world
                // is clean again.
                summary += "; left " + scaffold.left() + " scaffold blocks behind"
                        + (scaffold.failure().isBlank() ? "" : " (" + scaffold.failure() + ")");
                return TaskStatus.FAILED;
            }
        }
        return TaskStatus.RUNNING;
    }

    /**
     * Reads the cells this run filled, in bounded slices, and only then reports what the build did. A cell that no
     * longer holds its block is not a finished build: it is remaining work, so the task goes back to the ordinary
     * placement path for that cell, keeping the resume record and the repair logic it already has. The pass runs again
     * afterwards, and a cell that keeps coming back is reported by name instead of being called a success.
     */
    private TaskStatus verify(TaskContext c) {
        ServerLevel level = c.level();
        int end = Math.min(verifyOrder.size(), verifyCursor + VERIFY_CELLS_PER_TICK);
        for (; verifyCursor < end; verifyCursor++) {
            BlockPos pos = verifyOrder.get(verifyCursor);
            verifyScanned++;
            BlockState wanted = builtCells.get(pos);
            if (wanted != null && !intact(level, pos, wanted)) {
                invalidated.put(pos, wanted);
            }
        }
        if (verifyCursor < verifyOrder.size()) {
            return TaskStatus.RUNNING;
        }
        if (invalidated.isEmpty()) {
            if (verifyRepairCount > 0 && !summary.contains("changed by the world")) {
                summary += repairSuffix();
            }
            return pendingStatus;
        }
        return repairInvalidated(c);
    }

    /** The result line's tail when the last pass had to put cells back: the owner sees that the build was mended. */
    private String repairSuffix() {
        return verifyRepairCount == 1
                ? "; 1 repaired cell was changed by the world"
                : "; " + verifyRepairCount + " repaired cells were changed by the world";
    }

    /** A repaired cell is placed; the pass starts over so every other cell is read again against the new state. */
    private TaskStatus repaired(TaskContext c) {
        verifyingRepair = false;
        foundationRepair = null;
        verifyCursor = 0;
        verifyScanned = 0;
        invalidated.clear();
        passProgress = false;
        phase = Phase.VERIFY;
        return TaskStatus.RUNNING;
    }

    /** Sends the first invalidated cell back through placement, or names it once its repair budget is spent. */
    private TaskStatus repairInvalidated(TaskContext c) {
        BlockPos pos = invalidated.keySet().iterator().next();
        BlockState wanted = invalidated.get(pos);
        int repairs = verifyRepairs.merge(pos, 1, Integer::sum);
        invalidated.clear();
        if (repairs > MAX_VERIFY_REPAIRS) {
            return fail(
                    c,
                    new PlacementRefusal.Rejected(
                            toPos(pos),
                            describeState(wanted),
                            describeState(c.level().getBlockState(pos)),
                            repairs),
                    false);
        }
        verifyRepairCount++;
        verifyingRepair = true;
        deferred = new ArrayList<>();
        current = null;
        currentPlaced = null;
        currentPos = null;
        approach = null;
        passProgress = false;
        if (plannedCells.contains(pos)) {
            queue = List.of(blueprintSpecAt(pos));
            cursor = 0;
            phase = Phase.PLACE;
            return TaskStatus.RUNNING;
        }
        // A foundation block the world took away: no blueprint cell describes it, so the foundation pass rebuilds it
        // from the state this build put there, then walks the rest of its (already fine) short list.
        foundationRepair = new Placement.PlacedSpec(pos, wanted);
        foundation = List.of(foundationRepair);
        foundationIndex = 0;
        phase = Phase.FOUNDATION;
        return TaskStatus.RUNNING;
    }

    /** The blueprint spec of a planned cell, matched by world position to the plan this build placed. */
    private BlockSpec blueprintSpecAt(BlockPos pos) {
        for (int i = 0; i < placed.specs().size(); i++) {
            if (placed.specs().get(i).pos().equals(pos)) {
                return buildPlan.blocks().get(i);
            }
        }
        throw new IllegalStateException("no blueprint cell at " + coords(pos));
    }

    /**
     * Whether the cell still holds what this build put there. A single block keeps the build's own contract — the
     * wanted block, whatever connections vanilla recomputed — and a pair adds its partner through
     * {@link Parts#isComplete}. A stricter state match would send a correctly connected fence back to placement on
     * every pass and end in a failure over a cell that never needed work.
     */
    private static boolean intact(ServerLevel level, BlockPos pos, BlockState wanted) {
        return level.getBlockState(pos).getBlock() == wanted.getBlock()
                && (!Parts.isPair(wanted) || Parts.isComplete(level, pos, wanted));
    }

    private CreativeItemLease takeOne(TaskContext c, BlockState wanted) {
        Item item = Materials.itemFor(wanted);
        ItemMatcher matcher = ItemMatcher.parse(itemId(item)).orElse(null);
        if (matcher != null) {
            List<ItemStack> removed = InventoryOps.remove(c.companion().inventory(), matcher, 1);
            if (!removed.isEmpty()) {
                scaffold.spend(item);
                return CreativeItemLease.carried(removed.get(0));
            }
        }
        if (c.companion().getMainHandItem().is(item)) {
            ItemStack held = c.companion().getMainHandItem().split(1);
            if (!held.isEmpty()) {
                scaffold.spend(item);
                return CreativeItemLease.carried(held);
            }
        }
        return c.canUseCreativeAction(CreativeAction.FREE_MATERIALS)
                ? CreativeItemLease.synthetic(new ItemStack(item))
                : null;
    }

    private TaskStatus fail(TaskContext c, PlacementRefusal refusal, boolean siteFailure) {
        this.refusal = refusal;
        // A site check happens before any work, so the owner gets the bare cause; a placement refusal says what to do
        // next as well, because the build is already half done.
        summary = BuildReport.failed(refusal, siteFailure, resumeHint(c), selfRecoveries);
        lastRefusal = refusal;
        return complete(c, TaskStatus.FAILED);
    }

    private TaskStatus failAll(TaskContext c, List<PlacementRefusal> refusals) {
        if (refusals.isEmpty()) {
            return reject(c, "the site cannot be used");
        }
        this.refusal = refusals.getFirst();
        summary = BuildReport.failed(refusals, resumeHint(c), selfRecoveries);
        return complete(c, TaskStatus.FAILED);
    }

    /** A failure that is not a placement decision: a configuration problem or a cleanup result. */
    private TaskStatus reject(TaskContext c, String text) {
        summary = BuildReport.plain(text, selfRecoveries);
        return complete(c, TaskStatus.FAILED);
    }

    /** Tells the model where to resume, but only when there is something there to resume. */
    private String resumeHint(TaskContext c) {
        if (placed == null || !hasProgress(c.level())) {
            return "";
        }
        return "; half built at " + coords(origin) + " — resume it with build_structure at the same origin";
    }

    private boolean hasProgress(ServerLevel level) {
        if (placedCount > 0 || clearing.cleared() > 0 || foundationCount > 0) {
            return true;
        }
        if (scaffold != null && !scaffold.placed().isEmpty()) {
            return true;
        }
        for (Placement.PlacedSpec spec : placed.specs()) {
            if (level.getBlockState(spec.pos()).equals(spec.wanted())) {
                return true;
            }
        }
        return false;
    }

    private void persistForResume(TaskContext c) {
        if (scaffold == null || placed == null) {
            return;
        }
        // A stopped build offers the same coalesced snapshot every other checkpoint uses: the runner stops a task
        // outside its tick, so waiting for the disk here would stall whatever the tick is doing right now.
        offerInProgress(c);
        if (!inProgressStarted) {
            writeInProgress(c);
        }
    }

    /** Leftover scaffold is the one thing a cancelled build leaves in the world: the runner takes it down next. */
    @Override
    public Task cleanupAfterCancel(TaskContext c) {
        return scaffold == null || scaffold.placed().isEmpty() ? null : new ScaffoldCleanupTask(scaffold.placed());
    }

    @Override
    public void stop(TaskContext c) {
        pillarTargetY = null;
        c.companion().placement().clear();
        resetMovers(c);
        clearing.stop(c);
        if (takeBack != null) {
            takeBack.stop(c);
        }
        if (approach != null) {
            approach.stop(c);
        }
        supply.stop(c);
        if (scaffold != null) {
            scaffold.stop();
        }
        if (succeeded) {
            deleteInProgress(c);
        } else {
            // A cancellation is still a site with work done: keep it resumable at the same origin.
            persistForResume(c);
        }
    }

    /**
     * Offers a checkpoint while the scaffold grows, at most once per interval. The write happens on the runtime's
     * writer thread and only the newest offer of this build is written, so a fast scaffold costs one background write
     * per drain instead of one whole-blueprint write on every tick.
     *
     * <p>The first snapshot of a build carries the cells that are still wrong, which the later ones leave out. It is
     * offered the same way and only waits (bounded) for the store to say it reached the disk, so a slow disk never
     * holds the tick that starts the build. A writer that refuses it is not retried with the expensive scan: the
     * periodic snapshot that follows carries everything but that list, and a resumed build rescans the footprint.
     */
    private void syncInProgress(TaskContext c) {
        if (scaffold == null || placed == null) {
            return;
        }
        if (!firstCheckpoint.isEmpty()) {
            if (flushFirstCheckpoint(c)) {
                return;
            }
        }
        if (!inProgressStarted) {
            return;
        }
        if (!remainingKnown) {
            restoreFirstCheckpoint(c);
            return;
        }
        if (scaffold.placed().size() == writtenScaffoldCount) {
            return;
        }
        if (ticks - lastCheckpointTick < CHECKPOINT_INTERVAL_TICKS) {
            return;
        }
        offerInProgress(c);
    }

    /**
     * Waits, one tick at a time, for the first snapshot to be written. Returns true while the build should do nothing
     * else this tick; a snapshot that cannot be written is dropped after its bounded window, because every other
     * checkpoint carries the same state.
     */
    private boolean flushFirstCheckpoint(TaskContext c) {
        BlueprintStore store = checkpoints(c);
        reportCheckpointFailure(store);
        if (store.settled(id) || ++firstCheckpointTicks > FIRST_CHECKPOINT_MAX_TICKS) {
            // Whatever the disk did with it, no further read may answer for the first scan: a later periodic snapshot
            // carries the scaffold but not the remaining cells, and a record missing them is worse than no record.
            firstCheckpoint = List.of();
            firstCheckpointTicks = 0;
            inProgressStarted = true;
            return false;
        }
        return true;
    }

    /**
     * Re-offers the remaining cells a checkpoint that dropped them would lose. A terminal write or a refused first
     * submit leaves the record without the work left; the next periodic snapshot fills it back in from one rescan,
     * off the tick.
     */
    private void restoreFirstCheckpoint(TaskContext c) {
        if (remainingKnown || scaffold == null || placed == null) {
            return;
        }
        BlueprintStore store = checkpoints(c);
        try {
            List<Placement.PlacedSpec> still = remaining(c.level());
            List<BlockPos> cells = new ArrayList<>(still.size());
            for (Placement.PlacedSpec spec : still) {
                cells.add(spec.pos());
            }
            if (!store.saveInProgressSoon(snapshot(c, cells))) {
                return;
            }
            remainingKnown = true;
            checkpointOffers++;
        } catch (RuntimeException ignored) {
            // The build continues; the record without the remaining cells is only a coarser resume hint.
            reportCheckpointFailure(store);
        }
    }

    private void offerInProgress(TaskContext c) {
        if (scaffold == null || placed == null) {
            return;
        }
        BlueprintStore store = checkpoints(c);
        boolean accepted;
        try {
            // The remaining cells are not rescanned for a periodic checkpoint: a resumed build revalidates the
            // footprint anyway, and the scan would cost the server tick the whole point of writing off it.
            accepted = store.saveInProgressSoon(snapshot(c, List.of()));
        } catch (RuntimeException ignored) {
            // A full writer or a bad snapshot must not abort the build; the store counts the failure.
            reportCheckpointFailure(store);
            return;
        }
        reportCheckpointFailure(store);
        if (!accepted) {
            return;
        }
        inProgressStarted = true;
        writtenScaffoldCount = scaffold.placed().size();
        lastCheckpointTick = ticks;
        checkpointOffers++;
    }

    /**
     * Persists the build with the cells that are still wrong, without waiting for the disk. Used for the first
     * checkpoint, where the record should exist early in the build; {@link #syncInProgress} watches it until it lands.
     */
    private void writeInProgress(TaskContext c) {
        if (scaffold == null || placed == null) {
            return;
        }
        writeInProgressFromScan(c, remaining(c.level()));
    }

    /** The same offer, reusing a scan the caller already has. Best effort, like the periodic one. */
    private void writeInProgressFromScan(TaskContext c, List<Placement.PlacedSpec> remaining) {
        List<BlockPos> cells = new ArrayList<>(remaining.size());
        for (Placement.PlacedSpec spec : remaining) {
            cells.add(spec.pos());
        }
        firstCheckpoint = List.copyOf(cells);
        firstCheckpointTicks = 0;
        remainingKnown = false;
        inProgressStarted = false;
        writeInProgress(c, cells);
    }

    private void writeInProgress(TaskContext c, List<BlockPos> remaining) {
        if (scaffold == null || placed == null) {
            return;
        }
        BlueprintStore store = checkpoints(c);
        try {
            if (store.saveInProgressSoon(snapshot(c, remaining))) {
                remainingKnown = true;
            }
            lastCheckpointTick = ticks;
            checkpointOffers++;
        } catch (RuntimeException ignored) {
            // The build continues; only its ability to survive a reload is lost.
        } finally {
            reportCheckpointFailure(store);
        }
    }

    private BlueprintStore.InProgress snapshot(TaskContext c, List<BlockPos> remaining) {
        String owner = c.companion().ownerUuid() == null
                ? ""
                : c.companion().ownerUuid().toString();
        return new BlueprintStore.InProgress(
                blueprint,
                origin,
                rotation,
                clearSite,
                gather,
                scaffold.placed(),
                id,
                parts,
                remaining,
                owner,
                dimension);
    }

    /** One log line per episode of failed checkpoint writes; the build itself is unaffected. */
    private void reportCheckpointFailure(BlueprintStore store) {
        if (store.consecutiveWriteFailures() == 0) {
            checkpointFailureReported = false;
            return;
        }
        if (checkpointFailureReported) {
            return;
        }
        checkpointFailureReported = true;
        LOGGER.warn(
                "Build {} could not save its resume checkpoint ({}); the build continues and retries",
                id,
                store.lastWriteFailure());
    }

    /** The store this build keeps its resume record in; a store the test supplied wins over the runtime's. */
    private BlueprintStore checkpoints(TaskContext c) {
        if (recordStore != null) {
            return recordStore;
        }
        if (checkpoints == null) {
            checkpoints = BlueprintStore.forLevel(c.level(), c.checkpointWriter());
        }
        return checkpoints;
    }

    /**
     * Writes this build's resume record through {@code store} instead of the runtime's writer. For a test that has to
     * hold the disk still and watch one snapshot land; production never calls it.
     */
    public BuildTask withRecordStore(BlueprintStore store) {
        this.recordStore = store;
        return this;
    }

    private void deleteInProgress(TaskContext c) {
        inProgressStarted = false;
        checkpoints(c).deleteInProgress(id);
    }

    /**
     * Removes the record of a finished build without waiting for it. The runtime's writer is bounded and may be busy
     * with an older snapshot; asking it to delete is what keeps a slow disk out of the tick that reports the result.
     * A writer that refuses the request is retried on the next tick, and the build is over either way — a stale
     * record is data, not a reason to hold the result.
     */
    private void releaseInProgress(TaskContext c) {
        inProgressStarted = false;
        BlueprintStore store = checkpoints(c);
        try {
            // One request is enough: the writer serializes the delete behind any snapshot it is already writing, and
            // whatever was pending for this build is dropped under the same lock.
            store.deleteInProgressSoon(id);
        } catch (RuntimeException ignored) {
            // A record left behind is stale data, never a failed build: the build itself is over.
        }
    }

    /**
     * Keeps the record of a failed build truthful. The first snapshot was taken before the first block and the
     * periodic ones carry no remaining list, so the record is filled in again with the cell that refused the build
     * and the ones still missing. The offered write is coalesced and runs on the writer thread, so the failing tick
     * never waits for the disk; the task stays alive while the writer settles its last offer (bounded).
     */
    private TaskStatus releaseFailed(TaskContext c) {
        if (scaffold == null || placed == null) {
            return TaskStatus.FAILED;
        }
        BlueprintStore store = checkpoints(c);
        if (!releaseRequested) {
            List<BlockPos> cells = failedRemaining(c.level());
            if (store.saveInProgressSoon(snapshot(c, cells))) {
                releaseRequested = true;
                releaseTicks = 0;
            }
            return TaskStatus.RUNNING;
        }
        reportCheckpointFailure(store);
        if (store.settled(id) || ++releaseTicks > FAILED_RELEASE_MAX_TICKS) {
            return TaskStatus.FAILED;
        }
        return TaskStatus.RUNNING;
    }

    /** Every cell of the plan the world does not hold, starting with the one the refusal named. */
    private List<BlockPos> failedRemaining(ServerLevel level) {
        List<BlockPos> cells = new ArrayList<>();
        if (lastRefusal != null) {
            BlockPos blamed = new BlockPos(
                    lastRefusal.pos().x(),
                    lastRefusal.pos().y(),
                    lastRefusal.pos().z());
            for (Placement.PlacedSpec spec : placed.specs()) {
                if (spec.pos().equals(blamed) && !Parts.isComplete(level, blamed, spec.wanted())) {
                    cells.add(blamed);
                    break;
                }
            }
        }
        for (Placement.PlacedSpec spec : remaining(level)) {
            if (!cells.contains(spec.pos())) {
                cells.add(spec.pos());
            }
        }
        return cells;
    }

    @Override
    public long progressStamp() {
        return placedCount;
    }

    @Override
    public String describe() {
        String part = "";
        if (structure != null && current != null) {
            PartKind role = structure.roleOf(current);
            if (role != null && role != PartKind.OTHER) {
                part = ", " + role.id();
            }
        }
        return "building " + blueprint.name() + part + ": " + done + "/" + total + " blocks at " + coords(origin);
    }

    @Override
    public List<DebugTarget> debugTargets() {
        BlockPos pos = null;
        String detail = "Place build block";
        if (phase == Phase.CLEAR) {
            pos = clearing.target();
            detail = "Clear build site";
        } else if (phase == Phase.FOUNDATION && foundationIndex < foundation.size()) {
            pos = foundation.get(foundationIndex).pos();
            detail = "Build foundation";
        } else if (phase == Phase.PLACE) {
            pos = currentPos;
        } else if (phase == Phase.VERIFY && verifyCursor < verifyOrder.size()) {
            pos = verifyOrder.get(verifyCursor);
            detail = "Verify build";
        } else if (phase == Phase.TAKE && supply.target() != null) {
            pos = supply.target();
            detail = "Take materials from storage";
        }
        if (pos == null) {
            return List.of();
        }
        return List.of(new DebugTarget(
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                phase == Phase.CLEAR ? DebugAction.BREAK : phase == Phase.TAKE ? DebugAction.USE : DebugAction.PLACE,
                detail));
    }

    @Override
    public List<WorkSet> debugWorkSets() {
        if (placed == null || placed.specs().isEmpty()) return List.of();
        // A large build is rescanned every four ticks: index the order once instead of calling indexOf per block.
        Map<BlockSpec, Integer> orderIndex = WorkSetOrder.firstIndex(order);
        List<WorkCell> active = new ArrayList<>();
        List<WorkCell> finished = new ArrayList<>();
        int doneCount = 0;
        int nextCount = 0;
        int pendingCount = 0;
        for (int i = 0; i < placed.specs().size(); i++) {
            Placement.PlacedSpec placedSpec = placed.specs().get(i);
            BlockSpec spec = buildPlan.blocks().get(i);
            Integer index = orderIndex.get(spec);
            boolean deferredPending = deferred.contains(spec);
            WorkStatus status;
            if (index == null) status = WorkStatus.DONE;
            else if (current != null && current.equals(spec)) status = WorkStatus.NEXT;
            else if (index < cursor && !deferredPending) status = WorkStatus.DONE;
            else status = WorkStatus.PENDING;
            switch (status) {
                case DONE -> {
                    doneCount++;
                    if (finished.size() < WorkSetBudget.MAX_WORK_CELLS) finished.add(workCell(placedSpec, status));
                }
                case NEXT -> {
                    nextCount++;
                    if (active.size() < WorkSetBudget.MAX_WORK_CELLS) active.add(workCell(placedSpec, status));
                }
                case PENDING -> {
                    pendingCount++;
                    if (active.size() < WorkSetBudget.MAX_WORK_CELLS) active.add(workCell(placedSpec, status));
                }
                case SKIPPED -> {
                    // A build does not skip cells; the count stays part of the invariant only.
                }
            }
        }
        // Send the cells still to be placed first; finished cells only fill the remaining wire budget.
        List<WorkCell> cells = new ArrayList<>(Math.min(WorkSetBudget.MAX_WORK_CELLS, active.size() + finished.size()));
        for (WorkCell cell : active) {
            if (cells.size() >= WorkSetBudget.MAX_WORK_CELLS) break;
            cells.add(cell);
        }
        for (WorkCell cell : finished) {
            if (cells.size() >= WorkSetBudget.MAX_WORK_CELLS) break;
            cells.add(cell);
        }
        int totalCount = placed.specs().size();
        return List.of(new WorkSet(
                blueprint.name(),
                WorkKind.BUILD,
                totalCount,
                doneCount,
                nextCount,
                pendingCount,
                0,
                cells.size() < totalCount,
                cells));
    }

    private static WorkCell workCell(Placement.PlacedSpec placedSpec, WorkStatus status) {
        return new WorkCell(
                placedSpec.pos().getX(),
                placedSpec.pos().getY(),
                placedSpec.pos().getZ(),
                DebugAction.PLACE,
                status,
                "Place build block");
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String debugStatus() {
        String cell = currentPos == null ? "-" : coords(currentPos);
        String why = refusal != null
                ? refusal.cause()
                : asideTarget != null ? "stepping aside" : takeBack != null ? "taking your block back" : "building";
        int tries = currentPos == null ? 0 : attempts.getOrDefault(currentPos, 0);
        return "build " + stage() + ": " + why + " at " + cell + ", stance "
                + (stance == null ? "-" : coords(stance)) + ", attempts " + tries + ", recoveries "
                + selfRecoveries + ", deferred " + deferred.size() + ", progress " + passProgress
                + ", repairs " + verifyRepairCount + ", checkpoints " + checkpointOffers
                + (checkpointFailureReported ? " (write failed)" : "");
    }

    /** The phase in the words of the work it does, with the site scan's progress while it runs. */
    private String stage() {
        return switch (phase) {
            case CHECK -> "checking the site";
            case SITE ->
                stagedSite == null
                        ? "checking the site"
                        : "checking the site " + stagedSite.scanned() + "/" + stagedSite.total();
            case TAKE -> "taking materials";
            case CLEAR -> "clearing the site";
            case FOUNDATION -> "building the foundation";
            case PLACE -> "placing blocks";
            case CLEANUP -> "cleaning up";
            case VERIFY -> "verifying the build " + verifyScanned + "/" + verifyOrder.size();
        };
    }

    /** The finished building, named after its blueprint; a "wheat_farm" blueprint becomes a farm, not a house. */
    @Override
    public PlaceCandidate placeCandidate() {
        if (dimension.isBlank()) {
            return null;
        }
        String label = PlaceNames.humanize(blueprint.name());
        int span = Math.max(blueprint.width(), blueprint.depth()) / 2 + 2;
        return new PlaceCandidate(
                PlaceKind.inferFromName(blueprint.name()),
                label,
                label,
                dimension,
                new Pos(origin.getX(), origin.getY(), origin.getZ()),
                Math.clamp(span, 1, Place.RADIUS_MAX),
                PlaceSource.BUILD);
    }

    private static String itemId(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    private static String blockId(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
    }

    private static String describeState(BlockState state) {
        return BlockStateParser.serialize(state);
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static Pos toPos(BlockPos pos) {
        return new Pos(pos.getX(), pos.getY(), pos.getZ());
    }

    private static PlacementRefusal protectedRefusal(Pos pos, Place place) {
        return new PlacementRefusal.Protected(
                pos,
                place.name(),
                place.kind().name().toLowerCase(Locale.ROOT),
                place.radius(),
                place.anchor().x(),
                place.anchor().z(),
                0);
    }
}
