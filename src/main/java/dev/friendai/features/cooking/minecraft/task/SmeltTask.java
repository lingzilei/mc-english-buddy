package dev.friendai.features.cooking.minecraft.task;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.DebugTarget;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.cooking.minecraft.CookingWait;
import dev.friendai.features.cooking.minecraft.FuelPolicy;
import dev.friendai.features.cooking.minecraft.FurnaceJob;
import dev.friendai.features.cooking.minecraft.FurnaceSlots;
import dev.friendai.features.crafting.Recipe;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.StationPolicy;
import dev.friendai.features.crafting.minecraft.RecipeIndex;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.ProtectionText;
import dev.friendai.task.interact.PlaceSpot;
import dev.friendai.task.inventory.DropSettle;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BlockBreaker;
import dev.friendai.world.movement.Approach;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Smelts or cooks items from the inventory with real fuel and time. Short jobs are waited out; long ones are
 * loaded into up to three furnaces and reported by the watcher when they finish.
 */
public final class SmeltTask implements Task {
    /** How many free stations one job spreads over. */
    static final int MAX_FURNACES = 3;

    /** How far a station the companion places is looked for. */
    private static final int PLACE_RADIUS = 4;

    /** How long a taken-back station gets to land and leave its pickup delay before the next one. */
    private static final int SETTLE_TICKS = 20;

    private enum Phase {
        CRAFT_STATION,
        SEEK_SPOT,
        APPROACH_SPOT,
        PLACE_STATION,
        APPROACH_STATION,
        LOAD,
        WAIT,
        LEAVING,
        DONE
    }

    record Target(BlockPos pos, AbstractFurnaceBlockEntity furnace, boolean placedByMe) {}

    private final ItemMatcher input;
    private final int count;
    private final @Nullable Station forced;
    private final @Nullable ItemMatcher fuel;
    private final CookingWait waitRequest;
    private final StationPolicy policy;
    private final int waitLimitTicks;
    /**
     * What the caller needs this to produce, or null when any result of the input is fine. Checked against the
     * selected station's own recipe before anything is loaded, so a station that would turn the input into another
     * item never consumes it.
     */
    private final @Nullable String expectedOutput;

    private RecipeIndex index;
    private String failure;
    private String summary = "";
    private List<ItemStack> selected = List.of();
    private Station kind;
    private int cookTicks;
    private boolean waitMode;
    private String fuelNote;

    private Phase phase = Phase.LOAD;
    private int targetIndex;
    private Approach approach;
    private final List<BlockPos> pendingStations = new ArrayList<>();
    private final List<Target> targets = new ArrayList<>();
    private final CraftingTaskFactory craftingTaskFactory;
    private Task craftTask;

    private BlockPos spot;
    private BlockPos against;
    private Direction face;

    private int waitTicks;
    private int collected;
    private String waitSummaryBase = "";
    private final List<BlockPos> takeBacks = new ArrayList<>();
    private final List<String> stationNotes = new ArrayList<>();
    private int takeBackIndex;
    private BlockBreaker breaker;
    /** The wait for a taken-back station's drop to land, ticked before moving on to the next one. */
    private DropSettle settle;

    private int loadedCount;
    private int stationsLoaded;
    /** The requested count, captured before loading consumes the selected stacks. */
    private int requested;
    /** Selected inputs that neither started nor wait for a free station: they stay in the inventory. */
    private int unstartedCount;

    private String unstartedReason;
    private String outputId;

    /** A task rebuilt from its wait checkpoint: its inputs are already in the stations and must not be planned again. */
    private boolean restored;
    /** The item ids this job's inputs cook into: what a campfire's ground drops must match to count. */
    private final Set<String> expectedOutputs = new LinkedHashSet<>();
    /**
     * How many items of each input this job loaded into a station and has not seen finish yet. A station repurposed by
     * another player may hold a result this batch would also produce; only a result of one of these known shares is
     * collected as this batch's. A restored batch re-derives its outstanding shares from the live input slots.
     */
    private final Map<String, Integer> pendingShares = new LinkedHashMap<>();
    /** False until a restored batch has read the outstanding shares out of its stations, once. */
    private boolean sharesSeeded;

    private final Set<String> fuelsUsed = new LinkedHashSet<>();
    private final List<ItemStack> waitingInputs = new ArrayList<>();
    private Approach waitApproach;

    public SmeltTask(
            ItemMatcher input,
            int count,
            @Nullable Station forced,
            @Nullable ItemMatcher fuel,
            boolean forceWait,
            StationPolicy policy,
            int waitLimitTicks) {
        this(
                input,
                count,
                forced,
                fuel,
                forceWait ? CookingWait.WAIT : CookingWait.AUTO,
                policy,
                waitLimitTicks,
                CraftingTaskFactory.UNAVAILABLE);
    }

    public SmeltTask(
            ItemMatcher input,
            int count,
            @Nullable Station forced,
            @Nullable ItemMatcher fuel,
            boolean forceWait,
            StationPolicy policy,
            int waitLimitTicks,
            CraftingTaskFactory craftingTaskFactory) {
        this(
                input,
                count,
                forced,
                fuel,
                forceWait ? CookingWait.WAIT : CookingWait.AUTO,
                policy,
                waitLimitTicks,
                craftingTaskFactory);
    }

    /** The same task, refusing a station whose recipe would produce something other than {@code expectedOutput}. */
    public SmeltTask(
            ItemMatcher input,
            int count,
            @Nullable Station forced,
            @Nullable ItemMatcher fuel,
            boolean forceWait,
            StationPolicy policy,
            int waitLimitTicks,
            CraftingTaskFactory craftingTaskFactory,
            @Nullable String expectedOutput) {
        this(
                input,
                count,
                forced,
                fuel,
                forceWait ? CookingWait.WAIT : CookingWait.AUTO,
                policy,
                waitLimitTicks,
                craftingTaskFactory,
                expectedOutput);
    }

    public SmeltTask(
            ItemMatcher input,
            int count,
            @Nullable Station forced,
            @Nullable ItemMatcher fuel,
            CookingWait wait,
            StationPolicy policy,
            int waitLimitTicks,
            CraftingTaskFactory craftingTaskFactory) {
        this(input, count, forced, fuel, wait, policy, waitLimitTicks, craftingTaskFactory, null);
    }

    /** The same task, refusing a station whose recipe would produce something other than {@code expectedOutput}. */
    public SmeltTask(
            ItemMatcher input,
            int count,
            @Nullable Station forced,
            @Nullable ItemMatcher fuel,
            CookingWait wait,
            StationPolicy policy,
            int waitLimitTicks,
            CraftingTaskFactory craftingTaskFactory,
            @Nullable String expectedOutput) {
        if (input == null) {
            throw new IllegalArgumentException("smelt input must not be empty");
        }
        if (count <= 0) {
            throw new IllegalArgumentException("smelt count must be positive: " + count);
        }
        this.input = input;
        this.count = count;
        this.forced = forced;
        this.fuel = fuel;
        this.waitRequest = wait == null ? CookingWait.AUTO : wait;
        this.policy = policy == null ? StationPolicy.AUTO : policy;
        this.waitLimitTicks = Math.max(1, waitLimitTicks);
        this.craftingTaskFactory = craftingTaskFactory == null ? CraftingTaskFactory.UNAVAILABLE : craftingTaskFactory;
        this.expectedOutput = expectedOutput == null || expectedOutput.isBlank() ? null : expectedOutput.strip();
    }

    @Override
    public String type() {
        return "smelt_items";
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    @Override
    public void start(TaskContext c) {
        if (restored) return;
        try {
            plan(c);
        } catch (RuntimeException e) {
            failure = "can't smelt " + count + " " + input.label();
        }
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failure != null) {
            summary = failure;
            return TaskStatus.FAILED;
        }
        TaskStatus status = switch (phase) {
            case CRAFT_STATION -> tickCraft(c);
            case SEEK_SPOT -> findSpot(c);
            case APPROACH_SPOT -> tickApproachSpot(c);
            case PLACE_STATION -> placeStation(c);
            case APPROACH_STATION -> tickApproachStation(c);
            case LOAD -> loadAll(c);
            case WAIT -> tickWait(c);
            case LEAVING -> tickLeaving(c);
            case DONE -> TaskStatus.SUCCESS;
        };
        return status;
    }

    /**
     * A batch left in a station stays the station's and the watcher's: the restoration point is the wait checkpoint,
     * not a block the world still holds, so there is nothing to undo on cancellation.
     */
    @Override
    public void stop(TaskContext c) {
        settle = null;
        c.companion().getNavigation().stop();
        if (craftTask != null) {
            craftTask.stop(c);
            craftTask = null;
        }
        if (breaker != null) {
            breaker.stop(c);
            breaker = null;
        }
    }

    @Override
    public int waitingTicks() {
        return waitMode && phase == Phase.WAIT ? waitTicks : -1;
    }

    @Override
    public int waitingLimitTicks() {
        return waitMode && phase == Phase.WAIT ? waitDeadline() : 0;
    }

    /**
     * The deadline of the current wait, from the whole batch rather than the part already loaded: the share that
     * still waits for a free station needs its own cooking time, and a large batch is allowed to use all of it.
     */
    private int waitDeadline() {
        int stations = Math.max(1, Math.min(targets.size(), MAX_FURNACES));
        return estimate(kind, Math.max(1, requested), stations) * 3 / 2 + 600;
    }

    @Override
    public String describe() {
        if (waitMode && phase == Phase.WAIT) {
            return "waiting for " + targets.size() + " " + plural(targets.size()) + ": " + collected + "/" + requested
                    + " done";
        }
        return "smelting " + count + " " + input.label();
    }

    @Override
    public List<DebugTarget> debugTargets() {
        if (craftTask != null) {
            return craftTask.debugTargets();
        }
        if (phase == Phase.APPROACH_SPOT || phase == Phase.PLACE_STATION) {
            return target(spot, DebugAction.PLACE, "Place " + (kind == null ? "furnace" : kind.noun()));
        }
        if (phase == Phase.LEAVING) {
            BlockPos pos = breaker == null
                    ? (takeBackIndex < takeBacks.size() ? takeBacks.get(takeBackIndex) : null)
                    : breaker.target();
            return target(pos, DebugAction.BREAK, "Take back furnace");
        }
        if (phase == Phase.APPROACH_STATION && targetIndex < pendingStations.size()) {
            return target(pendingStations.get(targetIndex), DebugAction.SMELT, "Load furnace");
        }
        if (phase == Phase.LOAD && targets.isEmpty() && !pendingStations.isEmpty()) {
            return pendingStations.stream()
                    .map(pos -> new DebugTarget(pos.getX(), pos.getY(), pos.getZ(), DebugAction.SMELT, "Load furnace"))
                    .toList();
        }
        if ((phase == Phase.LOAD || phase == Phase.WAIT) && !targets.isEmpty()) {
            return targets.stream()
                    .map(station -> new DebugTarget(
                            station.pos().getX(),
                            station.pos().getY(),
                            station.pos().getZ(),
                            DebugAction.SMELT,
                            "Smelt " + input.label()))
                    .toList();
        }
        return List.of();
    }

    private static List<DebugTarget> target(@Nullable BlockPos pos, DebugAction action, String detail) {
        return pos == null ? List.of() : List.of(new DebugTarget(pos.getX(), pos.getY(), pos.getZ(), action, detail));
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    /**
     * The wait itself is the only durable part of a smelt: the inputs already sit in the stations, so a restart that
     * repeated the request would either load a second batch or lose the finished one. Everything before WAIT can be
     * planned again from the world, so nothing is saved then.
     */
    @Override
    public String saveData() {
        if (!waitMode || phase != Phase.WAIT || targets.isEmpty() || kind == null) return null;
        StringBuilder text = new StringBuilder("v1");
        appendField(text, inputIds());
        appendField(text, String.valueOf(count));
        appendField(text, String.valueOf(waitRequest.name()));
        appendField(text, String.valueOf(requested));
        appendField(text, String.valueOf(loadedCount));
        appendField(text, String.valueOf(stationsLoaded));
        appendField(text, String.valueOf(collected));
        appendField(text, String.valueOf(waitTicks));
        appendField(text, String.valueOf(unstartedCount));
        appendField(text, kind == null ? "" : kind.name());
        appendField(text, policy.name());
        appendField(text, String.valueOf(waitLimitTicks));
        appendField(text, fuel == null ? "" : fuel.label());
        appendField(text, sanitize(unstartedReason));
        appendField(text, sanitize(fuelNote));
        appendField(text, outputId == null ? "" : outputId);
        appendField(text, String.join(";", expectedOutputs));
        List<String> waiting = new ArrayList<>();
        for (ItemStack stack : waitingInputs) {
            waiting.add(idOf(stack) + "," + stack.getCount());
        }
        appendField(text, String.join(";", waiting));
        List<String> stations = new ArrayList<>();
        for (Target target : targets) {
            stations.add(target.pos().asLong() + "," + target.placedByMe());
        }
        appendField(text, String.join(";", stations));
        return text.toString();
    }

    /**
     * The ids the batch accepts. A single-item matcher saves its own id or tag; a multi-item matcher (cooked food)
     * saves the ids it actually matched, because it has no single label to parse back.
     */
    private String inputIds() {
        if (input instanceof SetMatcher set) return String.join(",", set.ids());
        return input.label();
    }

    private static void appendField(StringBuilder text, String value) {
        text.append('|').append(value == null ? "" : value);
    }

    private static String sanitize(String value) {
        return value == null ? "" : value.replace('|', '/').replace(';', ',');
    }

    /** Rebuilds a waiting batch whose inputs are already in the saved stations; the caller validated the payload. */
    record SetMatcher(Set<String> ids) implements ItemMatcher {
        @Override
        public boolean test(ItemStack stack) {
            return !stack.isEmpty() && ids.contains(idOf(stack));
        }

        @Override
        public String label() {
            return ids.size() == 1 ? ids.iterator().next() : "raw food";
        }
    }

    static SmeltTask resumed(
            ItemMatcher input,
            int count,
            CookingWait waitRequest,
            @Nullable ItemMatcher fuel,
            StationPolicy policy,
            int waitLimitTicks,
            CraftingTaskFactory craftingTaskFactory,
            Station kind,
            int requested,
            int loadedCount,
            int stationsLoaded,
            int collected,
            int waitTicks,
            int unstartedCount,
            String unstartedReason,
            String fuelNote,
            @Nullable String outputId,
            List<String> expectedOutputs,
            List<ItemStack> waitingInputs,
            List<Target> targets) {
        SmeltTask task =
                new SmeltTask(input, count, null, fuel, CookingWait.WAIT, policy, waitLimitTicks, craftingTaskFactory);
        task.restored = true;
        task.phase = Phase.WAIT;
        task.waitMode = true;
        task.kind = kind;
        task.requested = requested;
        task.loadedCount = loadedCount;
        task.stationsLoaded = stationsLoaded;
        task.collected = collected;
        task.waitTicks = waitTicks;
        task.unstartedCount = unstartedCount;
        task.unstartedReason = unstartedReason;
        task.fuelNote = fuelNote;
        task.outputId = outputId;
        task.expectedOutputs.addAll(expectedOutputs);
        task.waitingInputs.addAll(waitingInputs);
        task.targets.addAll(targets);
        return task;
    }

    /** The saved station positions, so the restoring decoder can resolve them before building the task. */
    // ---------------------------------------------------------------- planning

    private void plan(TaskContext c) {
        index = RecipeIndex.of(c.level());
        selected = select(c.companion());
        if (selected.isEmpty()) {
            failure = "You (the companion) don't have " + input.label();
            return;
        }
        requested = total();
        String firstId = idOf(selected.get(0));
        if (index.cookingFrom(firstId).isEmpty()) {
            failure = firstId + " can't be smelted or cooked";
            return;
        }
        for (String id : distinctIds()) {
            if (index.cookingFrom(id).isEmpty()) {
                failure = id + " can't be smelted or cooked";
                return;
            }
        }

        kind = forced != null ? forced : chooseKind(c);
        if (kind == null) {
            failure = "no free station nearby and you can't make one";
            return;
        }
        Recipe recipe = recipeOn(kind, firstId);
        if (recipe == null) {
            if (forced != null) {
                failure = firstId + " can't be cooked " + forced.phrase();
                return;
            }
            kind = Station.FURNACE;
            recipe = recipeOn(kind, firstId);
            if (recipe == null) {
                failure = "no free station nearby and you can't make one";
                return;
            }
        }
        cookTicks = recipe.cookTicks();
        outputId = recipe.output();

        List<BlockPos> free = freeStations(c, kind);
        int stations = free.isEmpty() ? 1 : Math.min(free.size(), MAX_FURNACES);
        int estimate = estimate(kind, total(), stations);
        boolean resultNeeded = waitRequest == CookingWait.AUTO && planNeedsOutcome(c);
        boolean longJob = waitRequest != CookingWait.WAIT && estimate > waitLimitTicks;
        if (kind == Station.CAMPFIRE && longJob) {
            if (forced != null) {
                failure = "that would take too long on a campfire; ask your owner whether to wait or use a furnace";
                return;
            }
            kind = Station.FURNACE;
            recipe = recipeOn(kind, firstId);
            if (recipe == null) {
                failure = "that would take too long on a campfire; ask your owner whether to wait or use a furnace";
                return;
            }
            cookTicks = recipe.cookTicks();
            outputId = recipe.output();
            free = freeStations(c, kind);
            stations = free.isEmpty() ? 1 : Math.min(free.size(), MAX_FURNACES);
            estimate = estimate(kind, total(), stations);
        }
        waitMode = waitRequest == CookingWait.WAIT
                || waitRequest == CookingWait.AUTO && (estimate <= waitLimitTicks || resultNeeded);
        expectedOutputs.clear();
        for (String id : distinctIds()) {
            Recipe cooked = recipeOn(kind, id);
            if (cooked != null) {
                expectedOutputs.add(cooked.output());
            }
        }
        if (expectedOutput != null && (!expectedOutputs.isEmpty() && !expectedOutputs.contains(expectedOutput))) {
            // Nothing is loaded yet: refuse rather than spend the input on the wrong result.
            failure = input.label() + " would cook into " + String.join(", ", expectedOutputs) + " here, not "
                    + expectedOutput;
            return;
        }

        if (free.isEmpty()) {
            String stationItem = index.stationItem(kind);
            if (stationItem != null && hasItem(c.companion(), stationItem)) {
                phase = Phase.SEEK_SPOT;
                return;
            }
            if (kind == Station.FURNACE && stationItem != null) {
                craftTask = craftingTaskFactory.create(stationItem, 1, StationPolicy.KEEP);
                craftTask.start(c);
                phase = Phase.CRAFT_STATION;
                return;
            }
            failure = "no free " + kind.noun() + " nearby and you can't make one";
            return;
        }
        pendingStations.addAll(free);
        phase = Phase.APPROACH_STATION;
    }

    /**
     * True when the plan around this task starts another action after it, so that action consumes the finished
     * items. A step that collects the output itself is the plan's own way to get them, so it is not a request for
     * this task to wait.
     */
    private static boolean planNeedsOutcome(TaskContext c) {
        return c.followingPlannedAction()
                .map(next -> !next.tool().equals("collect_smelted"))
                .orElse(false);
    }

    private Station chooseKind(TaskContext c) {
        String firstId = idOf(selected.get(0));
        for (Station candidate : List.of(Station.BLAST_FURNACE, Station.SMOKER, Station.FURNACE)) {
            if (recipeOn(candidate, firstId) != null
                    && kindCoversAll(candidate)
                    && !freeStations(c, candidate).isEmpty()) {
                return candidate;
            }
        }
        if (recipeOn(Station.CAMPFIRE, firstId) != null
                && kindCoversAll(Station.CAMPFIRE)
                && !freeStations(c, Station.CAMPFIRE).isEmpty()) {
            return Station.CAMPFIRE;
        }
        for (Station candidate : List.of(Station.BLAST_FURNACE, Station.SMOKER, Station.FURNACE)) {
            if (recipeOn(candidate, firstId) != null && kindCoversAll(candidate)) {
                String item = index.stationItem(candidate);
                if (item != null && hasItem(c.companion(), item)) {
                    return candidate;
                }
            }
        }
        if (recipeOn(Station.FURNACE, firstId) != null && kindCoversAll(Station.FURNACE)) {
            return Station.FURNACE;
        }
        return null;
    }

    private boolean kindCoversAll(Station station) {
        for (String id : distinctIds()) {
            if (recipeOn(station, id) == null) {
                return false;
            }
        }
        return true;
    }

    private Recipe recipeOn(Station station, String itemId) {
        for (Recipe recipe : index.cookingFrom(itemId)) {
            if (recipe.station() == station) {
                return recipe;
            }
        }
        return null;
    }

    private List<BlockPos> freeStations(TaskContext c, Station station) {
        if (selected.isEmpty()) {
            return List.of();
        }
        Item expected = expectedItem(station, idOf(selected.get(0)));
        if (expected == null) {
            return List.of();
        }
        List<BlockPos> found = new ArrayList<>();
        for (BlockPos pos : Stations.nearbyAll(c.companion(), station, 64)) {
            if (station == Station.CAMPFIRE) {
                if (campfireHasRoom(c.level(), pos)) {
                    found.add(pos);
                }
            } else if (c.level().getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity furnace
                    && FurnaceSlots.isFreeFor(furnace, expectedItemInput(station), expected)) {
                found.add(pos);
            }
            if (found.size() >= MAX_FURNACES) {
                break;
            }
        }
        return found;
    }

    private Item expectedItemInput(Station station) {
        return BuiltInRegistries.ITEM.getValue(Identifier.parse(idOf(selected.get(0))));
    }

    private Item expectedItem(Station station, String itemId) {
        Recipe recipe = recipeOn(station, itemId);
        if (recipe == null) {
            return null;
        }
        return BuiltInRegistries.ITEM.getValue(Identifier.parse(recipe.output()));
    }

    private static boolean campfireHasRoom(ServerLevel level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof CampfireBlockEntity campfire)) {
            return false;
        }
        for (ItemStack stack : campfire.getItems()) {
            if (stack.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private int estimate(Station station, int total, int stations, int ticks) {
        if (station == Station.CAMPFIRE) {
            int batches = (total + 3) / 4;
            return batches * ticks;
        }
        int perStation = (total + stations - 1) / stations;
        return perStation * ticks;
    }

    private int estimate(Station station, int total, int stations) {
        return estimate(station, total, stations, cookTicks);
    }

    private List<String> distinctIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (ItemStack stack : selected) {
            ids.add(idOf(stack));
        }
        return List.copyOf(ids);
    }

    private List<ItemStack> select(CompanionEntity companion) {
        List<ItemStack> chosen = new ArrayList<>();
        int remaining = count;
        SimpleContainer inventory = companion.inventory();
        for (int slot = 0; slot < inventory.getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !input.test(stack)) {
                continue;
            }
            int take = Math.min(remaining, stack.getCount());
            chosen.add(stack.copyWithCount(take));
            remaining -= take;
        }
        return chosen;
    }

    private int total() {
        int total = 0;
        for (ItemStack stack : selected) {
            total += stack.getCount();
        }
        return total;
    }

    private static boolean hasItem(CompanionEntity companion, String itemId) {
        SimpleContainer inventory = companion.inventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty() && idOf(stack).equals(itemId)) {
                return true;
            }
        }
        return false;
    }

    private static String idOf(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    // ---------------------------------------------------------------- placement

    private TaskStatus tickCraft(TaskContext c) {
        Task task = craftTask;
        if (task == null) {
            failure = "no free " + kind.noun() + " nearby and you can't make one";
            return TaskStatus.FAILED;
        }
        TaskStatus status = task.tick(c);
        if (status == TaskStatus.RUNNING) {
            return TaskStatus.RUNNING;
        }
        craftTask = null;
        if (status != TaskStatus.SUCCESS) {
            failure = "no free " + kind.noun() + " nearby and you can't make one: " + task.resultSummary();
            return TaskStatus.FAILED;
        }
        phase = Phase.SEEK_SPOT;
        return TaskStatus.RUNNING;
    }

    private TaskStatus findSpot(TaskContext c) {
        Optional<PlaceSpot.Spot> found = PlaceSpot.nearForStation(c.level(), c.companion(), PLACE_RADIUS);
        if (found.isEmpty()) {
            summary = "couldn't place a " + kind.noun() + ": no free spot nearby";
            return TaskStatus.FAILED;
        }
        PlaceSpot.Spot chosen = found.get();
        spot = chosen.pos();
        against = chosen.against();
        face = chosen.face();
        approach = new Approach(spot);
        phase = Phase.APPROACH_SPOT;
        return TaskStatus.RUNNING;
    }

    private TaskStatus tickApproachSpot(TaskContext c) {
        Approach.State state = approach.tick(c);
        if (state == Approach.State.MOVING) {
            return TaskStatus.RUNNING;
        }
        if (state == Approach.State.UNREACHABLE) {
            approach.stop(c);
            summary = "couldn't place a " + kind.noun() + ": can't reach the spot";
            return TaskStatus.FAILED;
        }
        approach = null;
        phase = Phase.PLACE_STATION;
        return TaskStatus.RUNNING;
    }

    private TaskStatus placeStation(TaskContext c) {
        String noun = kind.noun();
        Optional<String> problem = PlaceSpot.problem(c.level(), spot, c.companion());
        if (problem.isPresent()) {
            summary = "couldn't place a " + noun + ": " + problem.get();
            return TaskStatus.FAILED;
        }
        Optional<PlaceSpot.Spot> current = PlaceSpot.spotAt(c.level(), spot);
        if (current.isEmpty()) {
            summary = "couldn't place a " + noun + ": nothing to place against at " + coords(spot);
            return TaskStatus.FAILED;
        }
        against = current.get().against();
        face = current.get().face();
        if (!c.companion().hands().canInteract(spot)) {
            summary = "couldn't place a " + noun + ": " + coords(spot) + " is " + ProtectionText.describe(c, spot);
            return TaskStatus.FAILED;
        }
        String stationItem = index.stationItem(kind);
        ItemStack held = stationItem == null ? ItemStack.EMPTY : takeOne(c.companion(), stationItem);
        if (held.isEmpty()) {
            summary = "couldn't place a " + noun + ": no " + noun + " in the inventory";
            return TaskStatus.FAILED;
        }
        c.companion().hands().place(held, against, face);
        if (!isStationBlock(c.level().getBlockState(spot), kind)) {
            summary = "couldn't place a " + noun + ": the block did not appear at " + coords(spot);
            return TaskStatus.FAILED;
        }
        AbstractFurnaceBlockEntity furnace =
                c.level().getBlockEntity(spot) instanceof AbstractFurnaceBlockEntity be ? be : null;
        targets.add(new Target(spot, furnace, true));
        spot = null;
        phase = Phase.LOAD;
        return TaskStatus.RUNNING;
    }

    private static boolean isStationBlock(BlockState state, Station station) {
        if (station == Station.CAMPFIRE) {
            return state.is(BlockTags.CAMPFIRES);
        }
        Block block = Stations.block(station);
        return block != null && state.is(block);
    }

    /** One item of the given id from the inventory, never the main hand. */
    private static ItemStack takeOne(CompanionEntity companion, String itemId) {
        SimpleContainer inventory = companion.inventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty() && idOf(stack).equals(itemId)) {
                ItemStack one = stack.split(1);
                if (stack.isEmpty()) {
                    inventory.setItem(slot, ItemStack.EMPTY);
                }
                inventory.setChanged();
                return one;
            }
        }
        return ItemStack.EMPTY;
    }

    // ---------------------------------------------------------------- approaching and loading

    private TaskStatus tickApproachStation(TaskContext c) {
        if (targetIndex >= pendingStations.size()) {
            if (targets.isEmpty()) {
                summary = "can't reach any " + kind.noun();
                return TaskStatus.FAILED;
            }
            phase = Phase.LOAD;
            return TaskStatus.RUNNING;
        }
        BlockPos pos = pendingStations.get(targetIndex);
        if (approach == null) {
            approach = new Approach(pos);
        }
        Approach.State state = approach.tick(c);
        if (state == Approach.State.MOVING) {
            return TaskStatus.RUNNING;
        }
        approach = null;
        targetIndex++;
        if (state == Approach.State.UNREACHABLE) {
            return TaskStatus.RUNNING;
        }
        if (!c.companion().hands().canInteract(pos)) {
            return TaskStatus.RUNNING;
        }
        if (kind == Station.CAMPFIRE) {
            if (!campfireHasRoom(c.level(), pos)) {
                return TaskStatus.RUNNING;
            }
            targets.add(new Target(pos, null, false));
            return TaskStatus.RUNNING;
        }
        if (!(c.level().getBlockEntity(pos) instanceof AbstractFurnaceBlockEntity furnace)) {
            return TaskStatus.RUNNING;
        }
        Item expected = expectedItem(kind, idOf(selected.get(0)));
        Item inputItem = expectedItemInput(kind);
        if (expected == null || inputItem == null || !FurnaceSlots.isFreeFor(furnace, inputItem, expected)) {
            return TaskStatus.RUNNING;
        }
        targets.add(new Target(pos, furnace, false));
        return TaskStatus.RUNNING;
    }

    private TaskStatus loadAll(TaskContext c) {
        if (targets.isEmpty()) {
            summary = "can't reach any " + kind.noun();
            return TaskStatus.FAILED;
        }
        List<ItemStack> remainingInputs = new ArrayList<>(selected);
        int perStation = (requested + targets.size() - 1) / targets.size();
        int loadedTotal = 0;
        int stationsLoaded = 0;
        List<ItemStack> waiting = new ArrayList<>();
        String reason = null;
        for (Target target : targets) {
            List<ItemStack> share = takeUpTo(remainingInputs, perStation);
            if (share.isEmpty()) {
                break;
            }
            if (kind == Station.CAMPFIRE) {
                int loaded = placeOnCampfire(c, target, share);
                if (loaded <= 0) {
                    continue;
                }
                loadedTotal += loaded;
                stationsLoaded++;
                if (loaded < totalOf(share) && reason == null) {
                    reason = "a campfire holds four items at a time";
                }
                continue;
            }
            List<ItemStack> queue = new ArrayList<>(share);
            int loadedHere = loadOneType(c, target, queue);
            if (loadedHere < 0) {
                return TaskStatus.FAILED;
            }
            if (loadedHere <= 0) {
                remainingInputs.addAll(0, queue);
                if (reason == null) reason = "no room in the " + kind.noun();
                continue;
            }
            loadedTotal += loadedHere;
            stationsLoaded++;
            if (!waitMode) {
                addJob(c, target, share.get(0), loadedHere);
                remainingInputs.addAll(0, queue);
                if (!queue.isEmpty() && reason == null) reason = "no room in the " + kind.noun();
            } else {
                waiting.addAll(queue);
            }
        }
        if (waitMode) {
            // A station change or a full result slot leaves the rest for the next round instead of dropping it.
            waiting.addAll(remainingInputs);
            remainingInputs.clear();
        }
        if (loadedTotal == 0) {
            summary = "couldn't load any " + kind.noun() + " with " + input.label();
            return TaskStatus.FAILED;
        }
        this.loadedCount = loadedTotal;
        this.stationsLoaded = stationsLoaded;
        this.waitingInputs.clear();
        this.waitingInputs.addAll(waiting);
        this.unstartedCount = Math.max(0, requested - loadedTotal - totalOf(waiting));
        this.unstartedReason = reason;
        if (waitMode) {
            phase = Phase.WAIT;
            waitTicks = 0;
            collected = 0;
            return TaskStatus.RUNNING;
        }
        return finishLoadAndLeave(loadedTotal, stationsLoaded);
    }

    private static int totalOf(List<ItemStack> stacks) {
        int total = 0;
        for (ItemStack stack : stacks) {
            total += stack.getCount();
        }
        return total;
    }

    /**
     * Loads one type at a time: a furnace input slot accepts a single item type, so anything else in the queue
     * waits for the next round. Returns the number loaded, or -1 when no allowed fuel is left.
     */
    private int loadOneType(TaskContext c, Target target, List<ItemStack> queue) {
        if (queue.isEmpty()) {
            return 0;
        }
        ItemStack first = queue.remove(0);
        int needed = first.getCount() * ticksFor(idOf(first));
        BlockState fuelState = c.level().getBlockState(target.pos());
        boolean lit = fuelState.hasProperty(AbstractFurnaceBlock.LIT) && fuelState.getValue(AbstractFurnaceBlock.LIT);
        if (target.furnace().getItem(1).isEmpty() && !lit) {
            // The whole share is about to be loaded as input; fuel must come from stock the job did not claim.
            FuelPolicy.FuelPick pick =
                    FuelPolicy.pick(c.companion(), c.level(), target.pos(), needed, fuel, reservedFor(queue, first));
            if (pick.stacks().isEmpty()) {
                summary = fuel == null
                        ? "You (the companion) have no fuel you are allowed to burn"
                        : "You (the companion) don't have " + fuel.label();
                return -1;
            }
            int covered = 0;
            int perItem = ticksFor(idOf(first));
            for (ItemStack fuelStack : pick.stacks()) {
                // The pick was made against this inventory; transferring only what actually fitted keeps the debit
                // and the insertion the same transfer. Stock a slot took but the bag could not give is put back, never
                // dropped.
                int placed = FurnaceSlots.loadFuel(target.furnace(), fuelStack);
                int debited = takeFromInventory(c.companion(), fuelStack, placed);
                if (debited < placed) putBack(c.companion(), fuelStack, placed - debited);
                fuelsUsed.add(idOf(fuelStack));
                covered += placed * burnTicksOf(c, target, fuelStack);
            }
            int enoughFor = covered / Math.max(1, perItem);
            if (enoughFor < first.getCount()) {
                fuelNote = "only enough fuel for " + Math.max(0, enoughFor) + " of " + first.getCount();
            }
        }
        int loaded = FurnaceSlots.load(target.furnace(), first, ItemStack.EMPTY);
        int debited = takeFromInventory(c.companion(), first, loaded);
        // Only stock that actually reached the slot is credited; anything the slot took but the bag no longer held
        // goes back so the inventory and the furnace agree on the same transfer.
        if (debited < loaded) putBack(c.companion(), first, loaded - debited);
        holdShare(first, loaded);
        if (loaded < first.getCount()) {
            queue.add(0, first.copyWithCount(first.getCount() - loaded));
        }
        return loaded;
    }

    private int placeOnCampfire(TaskContext c, Target target, List<ItemStack> share) {
        if (!(c.level().getBlockEntity(target.pos()) instanceof CampfireBlockEntity campfire)) {
            return 0;
        }
        int loaded = 0;
        for (ItemStack stack : share) {
            for (int i = 0; i < stack.getCount(); i++) {
                ItemStack one = new ItemStack(stack.getItem());
                // The campfire is a container: the item is taken from the bag first, exactly as a player does, and
                // returned if the campfire refuses it, so a refused or lost place never costs the companion anything.
                int debited = takeFromInventory(c.companion(), one, 1);
                if (debited < 1) break;
                if (!campfire.placeFood(c.level(), c.companion(), one)) {
                    putBack(c.companion(), one, 1);
                    break;
                }
                loaded++;
            }
        }
        return loaded;
    }

    private void addJob(TaskContext c, Target target, ItemStack firstOfShare, int loaded) {
        String inputId = idOf(firstOfShare);
        Recipe recipe = recipeOn(kind, inputId);
        String output = recipe == null ? inputId : recipe.output();
        c.companion()
                .furnaceJobs()
                .add(new FurnaceJob(
                        target.pos(),
                        c.level().dimension().identifier().toString(),
                        kind,
                        inputId,
                        output,
                        loaded,
                        target.placedByMe()));
    }

    /**
     * Everything this station's turn will load as input: the item being loaded now and the rest of the share still
     * waiting in the queue. Logs are cheap fuel and also inputs for charcoal, so the fuel pick must not spend it.
     */
    private static List<ItemStack> reservedFor(List<ItemStack> queue, ItemStack first) {
        List<ItemStack> reserved = new ArrayList<>(queue.size() + 1);
        reserved.add(first);
        reserved.addAll(queue);
        return reserved;
    }

    private TaskStatus finishLoadAndLeave(int loadedTotal, int stations) {
        if (unstartedCount > 0) {
            // A background load still has to start everything it was asked to load; only the collection is deferred.
            summary = partialSummary("loaded");
            phase = Phase.DONE;
            return TaskStatus.FAILED;
        }
        int estimate = estimate(kind, loadedTotal, stations);
        StringBuilder text = new StringBuilder("loaded ")
                .append(stations)
                .append(' ')
                .append(plural(stations))
                .append(" with ")
                .append(loadedTotal)
                .append(' ')
                .append(input.label())
                .append(", ready in about ")
                .append(seconds(estimate))
                .append(" s; report completion to your owner");
        if (fuelNote != null) {
            text.append("; ").append(fuelNote);
        }
        summary = text.toString();
        phase = Phase.DONE;
        return TaskStatus.SUCCESS;
    }

    /** Reports what started, what waits for a station and what stayed behind, so a partial admission is visible. */
    private String partialSummary(String verb) {
        StringBuilder text = new StringBuilder(verb)
                .append(' ')
                .append(loadedCount)
                .append(" of ")
                .append(requested)
                .append(' ')
                .append(input.label())
                .append(" in ")
                .append(stationsLoaded)
                .append(' ')
                .append(plural(stationsLoaded))
                .append("; ")
                .append(unstartedCount)
                .append(' ')
                .append(input.label())
                .append(" not started");
        if (unstartedReason != null) {
            text.append(": ").append(unstartedReason);
        }
        if (fuelNote != null) {
            text.append("; ").append(fuelNote);
        }
        return text.toString();
    }

    /** The wait-mode counterpart: what was collected before the blocker and what never started. */
    private String waitPartialSummary() {
        StringBuilder text = new StringBuilder("smelted ")
                .append(loadedCount)
                .append(' ')
                .append(input.label())
                .append(" into ")
                .append(collected)
                .append(' ')
                .append(outputName())
                .append(" in ")
                .append(stationsLoaded)
                .append(' ')
                .append(plural(stationsLoaded))
                .append("; ")
                .append(unstartedCount)
                .append(' ')
                .append(input.label())
                .append(" not started");
        if (unstartedReason != null) {
            text.append(": ").append(unstartedReason);
        }
        if (fuelNote != null) {
            text.append("; ").append(fuelNote);
        }
        return text.toString();
    }

    private static final int WAIT_INTERVAL = 20;

    private TaskStatus tickWait(TaskContext c) {
        waitTicks++;
        int deadline = waitDeadline();
        if (waitTicks > deadline) {
            summary = "the " + kind.noun() + " took too long; " + collected + " " + outputName() + " collected so far";
            return TaskStatus.FAILED;
        }

        BlockPos first = targets.get(0).pos();
        Vec3 center = Vec3.atCenterOf(first);
        if (c.companion().getEyePosition().distanceTo(center) > Approach.REACH) {
            if (waitApproach == null) {
                waitApproach = new Approach(first);
            }
            if (waitApproach.tick(c) == Approach.State.MOVING) {
                return TaskStatus.RUNNING;
            }
            waitApproach = null;
        } else {
            c.companion().facing().lookAt(center, 2);
        }

        if (waitTicks % WAIT_INTERVAL != 0) {
            return TaskStatus.RUNNING;
        }

        if (restored && !sharesSeeded) {
            // A restored batch does not know what it loaded: the live input slots are its outstanding shares.
            for (Target target : targets) {
                if (target.furnace() != null && kind != Station.CAMPFIRE) {
                    seedShares(target.furnace());
                }
            }
            sharesSeeded = true;
        }
        boolean allDone = true;
        for (Target target : targets) {
            if (kind == Station.CAMPFIRE) {
                if (!(c.level().getBlockEntity(target.pos()) instanceof CampfireBlockEntity campfire)
                        || !campfireHoldsBatch(c, target, campfire)) {
                    summary = "the campfire at " + coords(target.pos()) + " no longer holds your batch; " + collected
                            + " " + outputName() + " collected so far";
                    return TaskStatus.FAILED;
                }
                // A campfire throws its results out with the vanilla pickup delay; WAIT_INTERVAL is longer than it.
                // Only this job's own cooked items count: an unrelated drop at our feet is not cooking progress.
                collected += c.companion().collectNearbyItems(3.0, e -> !e.hasPickUpDelay() && isExpectedOutput(e));
                if (campfireCooking(c.level(), target.pos())) {
                    allDone = false;
                }
                continue;
            }
            if (!(c.level().getBlockEntity(target.pos()) instanceof AbstractFurnaceBlockEntity furnace)) {
                summary = "the " + kind.noun() + " at " + coords(target.pos()) + " is gone; " + collected + " "
                        + outputName() + " collected so far";
                return TaskStatus.FAILED;
            }
            // The station is re-read before anything is taken or added: a furnace another player repurposed must not
            // hand its result over as this batch's, and a furnace the companion may no longer use is left untouched.
            if (!furnaceHoldsBatch(c, target, furnace)) {
                summary = "the " + kind.noun() + " at " + coords(target.pos())
                        + " no longer holds your batch of " + batchLabel() + "; " + collected + " " + outputName()
                        + " collected so far";
                return TaskStatus.FAILED;
            }
            if (target.furnace() != furnace) {
                // A different block entity at the same coordinate: the station this batch committed to is gone.
                summary = "the " + kind.noun() + " at " + coords(target.pos())
                        + " was replaced while you were waiting; " + collected + " " + outputName()
                        + " collected so far";
                return TaskStatus.FAILED;
            }
            // A share whose output is already in the result slot has finished: the result is its proof.
            retireShares(furnace);
            ItemStack result =
                    FurnaceSlots.takeResultInto(furnace, c.companion().inventory());
            if (!result.isEmpty()) {
                collected += result.getCount();
                FurnaceSlots.popExperience(c.level(), furnace, center);
            }
            ItemStack unfitted = furnace.getItem(2);
            if (!unfitted.isEmpty() && isBatchOutput(unfitted)) {
                // The bag took what it could hold; the rest stays in the station and this job does not claim it.
                summary = collected > 0
                        ? "collected " + collected + " " + outputName() + " so far; your inventory is full; "
                                + unfitted.getCount() + " " + idOf(unfitted) + " left in the " + kind.noun() + " at "
                                + coords(target.pos())
                        : "your inventory is full; " + unfitted.getCount() + " " + idOf(unfitted) + " left in the "
                                + kind.noun() + " at " + coords(target.pos());
                phase = Phase.DONE;
                return TaskStatus.FAILED;
            }
            ItemStack input = furnace.getItem(0);
            if (input.isEmpty()) {
                ItemStack queuedResult = furnace.getItem(2);
                if (!queuedResult.isEmpty() && isBatchOutput(queuedResult)) {
                    allDone = false;
                    continue;
                }
                if (!waitingInputs.isEmpty()) {
                    List<ItemStack> queue = new ArrayList<>();
                    queue.add(waitingInputs.remove(0));
                    int loaded = loadOneType(c, target, queue);
                    if (loaded < 0) {
                        return TaskStatus.FAILED;
                    }
                    waitingInputs.addAll(0, queue);
                    loadedCount += loaded;
                    allDone = false;
                } else if (sharesOutstanding()) {
                    // Nothing in the input, nothing cooking, nothing queued: the share this batch loaded is gone.
                    summary = "the " + kind.noun() + " at " + coords(target.pos())
                            + " lost the " + batchLabel() + " you loaded into it; " + collected + " " + outputName()
                            + " collected so far";
                    return TaskStatus.FAILED;
                }
                continue;
            }
            allDone = false;
            BlockState state = c.level().getBlockState(target.pos());
            boolean lit = state.hasProperty(AbstractFurnaceBlock.LIT) && state.getValue(AbstractFurnaceBlock.LIT);
            if (!lit && furnace.getItem(1).isEmpty()) {
                int needed = input.getCount() * ticksFor(idOf(input));
                // The input already in the furnace and anything still waiting for a station are claimed by this job
                // too; a log cooking into charcoal must not also be burned to cook itself.
                List<ItemStack> reserved = new ArrayList<>(waitingInputs);
                reserved.add(input);
                FuelPolicy.FuelPick pick =
                        FuelPolicy.pick(c.companion(), c.level(), target.pos(), needed, fuel, reserved);
                if (pick.stacks().isEmpty()) {
                    summary = "ran out of fuel; " + collected + " " + outputName() + " collected, "
                            + input.getCount() + " " + idOf(input) + " still in the " + kind.noun() + " at "
                            + coords(target.pos());
                    return TaskStatus.FAILED;
                }
                for (ItemStack fuelStack : pick.stacks()) {
                    int placed = FurnaceSlots.loadFuel(furnace, fuelStack);
                    int debited = takeFromInventory(c.companion(), fuelStack, placed);
                    if (debited < placed) putBack(c.companion(), fuelStack, placed - debited);
                    fuelsUsed.add(idOf(fuelStack));
                }
            }
        }
        if (allDone && !waitingInputs.isEmpty()) {
            allDone = false;
        }
        if (allDone && sharesOutstanding()) {
            // Shares this batch loaded are unaccounted for: the station lost them, so this is not a clean finish.
            allDone = false;
        }
        if (allDone && unstartedCount > 0) {
            // The loaded share finished, but part of the request never started: that is a blocker, not success.
            summary = waitPartialSummary();
            phase = Phase.DONE;
            return TaskStatus.FAILED;
        }
        if (allDone) {
            takeBackFuel(c);
            waitSummaryBase = "smelted " + loadedCount + " " + input.label() + " into " + collected + " " + outputName()
                    + " in " + stationsLoaded + " " + plural(stationsLoaded);
            if (fuelNote != null) {
                waitSummaryBase += "; " + fuelNote;
            }
            planLeaving(c);
            if (takeBacks.isEmpty()) {
                finishWait();
                return TaskStatus.SUCCESS;
            }
            phase = Phase.LEAVING;
            takeBackIndex = 0;
            return TaskStatus.RUNNING;
        }
        return TaskStatus.RUNNING;
    }

    /** Applies the station policy to the furnaces this task placed, after the job is done. */
    private void planLeaving(TaskContext c) {
        for (Target target : targets) {
            if (!target.placedByMe()) {
                continue;
            }
            BlockPos pos = target.pos();
            BlockState state = c.level().getBlockState(pos);
            if (!isStationBlock(state, kind)) {
                continue;
            }
            boolean base = policy == StationPolicy.AUTO && Stations.looksLikeBase(c.companion(), pos);
            if (policy == StationPolicy.KEEP || base) {
                stationNotes.add("placed a " + kind.noun() + " at " + coords(pos) + " and left it there"
                        + (base ? " (looks like a base)" : ""));
            } else if (!hasPickaxe(c.companion(), state)) {
                stationNotes.add("placed a " + kind.noun() + " at " + coords(pos)
                        + " but couldn't take it back: you have no pickaxe to pick it up");
            } else {
                takeBacks.add(pos);
            }
        }
    }

    private TaskStatus tickLeaving(TaskContext c) {
        if (settle != null) {
            if (!settle.tick(c)) {
                return TaskStatus.RUNNING;
            }
            settle = null;
            takeBackIndex++;
            return TaskStatus.RUNNING;
        }
        if (takeBackIndex >= takeBacks.size()) {
            finishWait();
            return TaskStatus.SUCCESS;
        }
        BlockPos pos = takeBacks.get(takeBackIndex);
        if (breaker == null) {
            breaker = new BlockBreaker(pos, state -> isStationBlock(state, kind));
        }
        BlockBreaker.State state = breaker.tick(c);
        if (state == BlockBreaker.State.WORKING) {
            return TaskStatus.RUNNING;
        }
        String why = breaker.reason(state);
        breaker = null;
        if (state == BlockBreaker.State.BROKEN || state == BlockBreaker.State.GONE) {
            stationNotes.add("placed a " + kind.noun() + " at " + coords(pos) + " and took it back");
            if (state == BlockBreaker.State.BROKEN) {
                // The drop lands after the vanilla pickup delay: take it before moving on.
                settle = new DropSettle(SETTLE_TICKS, DropSettle.INTERACT_RADIUS, null);
                return TaskStatus.RUNNING;
            }
        } else {
            stationNotes.add("placed a " + kind.noun() + " at " + coords(pos) + " but couldn't take it back: " + why);
        }
        takeBackIndex++;
        return TaskStatus.RUNNING;
    }

    private void finishWait() {
        StringBuilder text = new StringBuilder(waitSummaryBase);
        for (String note : stationNotes) {
            text.append("; ").append(note);
        }
        summary = text.toString();
        phase = Phase.DONE;
    }

    /** True when a carried tool can mine the block with drops. */
    static boolean hasPickaxe(CompanionEntity companion, BlockState state) {
        if (!state.requiresCorrectToolForDrops()) {
            return true;
        }
        SimpleContainer inventory = companion.inventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!stack.isEmpty() && stack.isCorrectToolForDrops(state)) {
                return true;
            }
        }
        return companion.getMainHandItem().isCorrectToolForDrops(state);
    }

    /** One line naming the batch this task loaded, for a failure that explains what the station no longer has. */
    private String batchLabel() {
        String ids = String.join("/", distinctIds());
        return ids.isEmpty() ? input.label() : ids;
    }

    /**
     * Whether the furnace still holds the batch this task loaded, and the companion may still use it. The input slot
     * must hold an item the batch accepts (empty is fine: the last share may already be cooking), the fuel slot only
     * what this task put there or the batch itself, and a queued result must be one this batch produces. Anything
     * else means another player repurposed the station, so the batch stops without taking or adding a single item.
     */
    private boolean furnaceHoldsBatch(TaskContext c, Target target, AbstractFurnaceBlockEntity furnace) {
        if (!mayUse(c, target)) {
            return false;
        }
        ItemStack in = furnace.getItem(0);
        if (!in.isEmpty() && !input.test(in)) {
            return false;
        }
        ItemStack fuelSlot = furnace.getItem(1);
        if (!fuelSlot.isEmpty()
                && !input.test(fuelSlot)
                && !isBatchOutput(fuelSlot)
                && !fuelSlot.is(Items.BUCKET)
                && !FuelPolicy.isFuel(fuelSlot)) {
            return false;
        }
        ItemStack result = furnace.getItem(2);
        return result.isEmpty() || (resultMatchesShare(result) && sharesFor(result) >= result.getCount());
    }

    /** The same rule for a campfire: every food slot is either the batch's own input or one of its results. */
    private boolean campfireHoldsBatch(TaskContext c, Target target, CampfireBlockEntity campfire) {
        if (!mayUse(c, target)) {
            return false;
        }
        for (ItemStack stack : campfire.getItems()) {
            if (stack.isEmpty()) continue;
            if (!input.test(stack) && !isBatchOutput(stack)) return false;
        }
        return true;
    }

    /**
     * Whether a queued result is this batch's own output. The batch knows the exact stacks it loaded; a result is
     * credited only when it is what one of those shares cooks into. A cook that finished since the last poll is not
     * in the live input slot any more, so any pending share whose output is this item explains it. A restored batch
     * has no record of its shares: the live input slot supplies them once, before the first collection.
     */
    private boolean resultMatchesShare(ItemStack result) {
        if (!isBatchOutput(result)) {
            return false;
        }
        if (sharesFor(result) > 0) {
            return true;
        }
        // A restored batch whose last share was already cooking has nothing left in the input slot to seed from;
        // its own checkpoint still names what the batch can produce, so that is the best identity available.
        return restored && !sharesOutstanding();
    }

    /** How many of this batch's outstanding shares cook into the queued result; a foreign stack exceeds them. */
    private int sharesFor(ItemStack result) {
        String resultId = BuiltInRegistries.ITEM.getKey(result.getItem()).toString();
        int total = 0;
        for (Map.Entry<String, Integer> share : pendingShares.entrySet()) {
            if (share.getValue() <= 0) continue;
            Recipe cooked = recipeOn(kind, share.getKey());
            if (cooked != null && cooked.output().equals(resultId)) {
                total += share.getValue();
            }
        }
        return total;
    }

    /** True while some item this batch loaded has neither come back as a result nor been seen cooking. */
    private boolean sharesOutstanding() {
        for (int left : pendingShares.values()) {
            if (left > 0) {
                return true;
            }
        }
        return false;
    }

    /** Retires the shares the queued result accounts for, so a later unrelated result is not credited to them. */
    private void retireShares(AbstractFurnaceBlockEntity furnace) {
        ItemStack queued = furnace.getItem(2);
        if (queued.isEmpty()) return;
        String resultId = BuiltInRegistries.ITEM.getKey(queued.getItem()).toString();
        int retiring = queued.getCount();
        for (Map.Entry<String, Integer> share : pendingShares.entrySet()) {
            if (retiring <= 0) return;
            Recipe cooked = recipeOn(kind, share.getKey());
            if (cooked == null || !cooked.output().equals(resultId)) continue;
            int settled = Math.min(retiring, share.getValue());
            share.setValue(share.getValue() - settled);
            retiring -= settled;
        }
    }

    /** Records what this batch just loaded, so only a result of one of these shares is ever collected as its own. */
    private void holdShare(ItemStack share, int amount) {
        if (amount <= 0) return;
        pendingShares.merge(idOf(share), amount, Integer::sum);
    }

    /**
     * A restored batch does not know what it loaded. The station still holds whatever has not finished, and everything
     * cooked since the save went with the collected count, so the live input slot holds the outstanding shares.
     */
    private void seedShares(AbstractFurnaceBlockEntity furnace) {
        ItemStack in = furnace.getItem(0);
        if (!in.isEmpty() && input.test(in)) {
            holdShare(in, in.getCount());
        }
    }

    /**
     * Access is re-read on every collection cycle, not just once on approach: a protection change or a locked
     * container that closed the station mid-batch stops the job instead of touching it.
     */
    private static boolean mayUse(TaskContext c, Target target) {
        return c.companion().hands().canInteract(target.pos());
    }

    private static boolean campfireCooking(ServerLevel level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof CampfireBlockEntity campfire)) {
            return false;
        }
        for (ItemStack stack : campfire.getItems()) {
            if (!stack.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private void takeBackFuel(TaskContext c) {
        for (Target target : targets) {
            if (target.furnace() == null) {
                continue;
            }
            // Only unburnt fuel this job put there, and only from the station it was put into and may still use.
            if (!(c.level().getBlockEntity(target.pos()) instanceof AbstractFurnaceBlockEntity furnace)
                    || furnace != target.furnace()
                    || !mayUse(c, target)) {
                continue;
            }
            ItemStack slot = furnace.getItem(1);
            if (slot.isEmpty()) {
                continue;
            }
            String id = idOf(slot);
            if (!fuelsUsed.contains(id) && !slot.is(Items.BUCKET)) {
                continue;
            }
            ItemStack taken = furnace.removeItem(1, slot.getCount());
            InventoryOps.insertOrDrop(c.companion(), taken);
        }
    }

    private int burnTicksOf(TaskContext c, Target target, ItemStack stack) {
        return FuelPolicy.burnTicks(c.level(), target.pos(), stack.copyWithCount(1));
    }

    private int ticksFor(String itemId) {
        Recipe recipe = recipeOn(kind, itemId);
        return recipe == null ? cookTicks : recipe.cookTicks();
    }

    private String outputName() {
        return outputId == null ? input.label() : outputId;
    }

    /** True when a station slot holds one of the items this batch cooks into. */
    private boolean isBatchOutput(ItemStack stack) {
        if (expectedOutputs.isEmpty()) {
            return false;
        }
        return expectedOutputs.contains(
                BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
    }

    /** True when a ground drop is one of the items this job's inputs cook into, not an unrelated pickup. */
    private boolean isExpectedOutput(ItemEntity entity) {
        if (expectedOutputs.isEmpty()) {
            return false;
        }
        return expectedOutputs.contains(
                BuiltInRegistries.ITEM.getKey(entity.getItem().getItem()).toString());
    }

    // ---------------------------------------------------------------- small helpers

    private String plural(int amount) {
        return amount == 1 ? kind.noun() : kind.noun() + "s";
    }

    private static String seconds(int ticks) {
        if (ticks % 20 == 0) {
            return Integer.toString(ticks / 20);
        }
        return String.format(Locale.ROOT, "%.1f", ticks / 20.0);
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static List<ItemStack> takeUpTo(List<ItemStack> pending, int budget) {
        List<ItemStack> share = new ArrayList<>();
        int left = budget;
        for (int i = 0; i < pending.size() && left > 0; i++) {
            ItemStack stack = pending.get(i);
            int take = Math.min(left, stack.getCount());
            share.add(stack.copyWithCount(take));
            stack.shrink(take);
            left -= take;
            if (stack.isEmpty()) {
                pending.remove(i);
                i--;
            }
        }
        return share;
    }

    /**
     * Returns stock that reached a station but could not be taken from the bag, so a partial or stale inventory leaves
     * the world and the carrier in the same state instead of creating or losing items.
     */
    private static void putBack(CompanionEntity companion, ItemStack wanted, int count) {
        if (count <= 0) return;
        SimpleContainer inventory = companion.inventory();
        ItemStack remainder = wanted.copyWithCount(count);
        for (int slot = 0; slot < inventory.getContainerSize() && !remainder.isEmpty(); slot++) {
            if (inventory.getItem(slot).isEmpty()) {
                inventory.setItem(slot, remainder);
                remainder = ItemStack.EMPTY;
            }
        }
        if (!remainder.isEmpty() && companion.level() instanceof ServerLevel level)
            companion.spawnAtLocation(level, remainder);
        inventory.setChanged();
    }

    private static int takeFromInventory(CompanionEntity companion, ItemStack wanted, int max) {
        int left = max;
        SimpleContainer inventory = companion.inventory();
        for (int slot = 0; slot < inventory.getContainerSize() && left > 0; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !ItemStack.isSameItemSameComponents(stack, wanted)) {
                continue;
            }
            int take = Math.min(left, stack.getCount());
            stack.shrink(take);
            left -= take;
            if (stack.isEmpty()) {
                inventory.setItem(slot, ItemStack.EMPTY);
            }
        }
        inventory.setChanged();
        return max - left;
    }
}
