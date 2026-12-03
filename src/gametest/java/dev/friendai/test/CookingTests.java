package dev.friendai.test;

import dev.friendai.debug.DebugAction;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.cooking.minecraft.FuelPolicy;
import dev.friendai.features.cooking.minecraft.FurnaceJob;
import dev.friendai.features.cooking.minecraft.FurnaceSlots;
import dev.friendai.features.cooking.minecraft.task.CollectSmeltedTask;
import dev.friendai.features.cooking.minecraft.task.CollectStationTask;
import dev.friendai.features.cooking.minecraft.task.CookFoodTask;
import dev.friendai.features.cooking.minecraft.task.CraftingTaskFactory;
import dev.friendai.features.cooking.minecraft.task.SmeltTask;
import dev.friendai.features.crafting.Recipe;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.StationPolicy;
import dev.friendai.features.crafting.minecraft.RecipeIndex;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.tools.MinecraftObtainSubtaskFactory;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public class CookingTests {
    /** Records the notices and task outcomes a companion's runner reports. */
    private static final class Result implements dev.friendai.server.execution.TaskEventSink {
        final List<String> notices = new java.util.ArrayList<>();
        dev.friendai.task.TaskStatus status;
        String summary;

        @Override
        public void onFinished(int id, String toolName, dev.friendai.task.TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {}

        @Override
        public void onNotice(String text) {
            notices.add(text);
        }
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void smeltDebugTargetShowsActiveFurnace(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 5);
        c.inventory().addItem(new ItemStack(Items.RAW_GOLD, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        c.inventory().addItem(new ItemStack(Items.FURNACE, 1));
        SmeltTask task = new SmeltTask(
                ItemMatcher.parse("minecraft:raw_gold").orElseThrow(),
                1,
                Station.FURNACE,
                null,
                false,
                StationPolicy.AUTO,
                20);
        TaskContext context = new TaskContext(c, h.getLevel());
        task.start(context);
        task.tick(context);
        h.assertTrue(
                task.debugTargets().stream().anyMatch(target -> target.action() == DebugAction.PLACE),
                "the selected furnace placement spot should be shown while the companion approaches");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void stationDebugTargetChangesFromCollectToBreak(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos station = h.absolutePos(new BlockPos(4, 2, 4));
        h.setBlock(new BlockPos(4, 2, 4), Blocks.FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 4);
        CollectStationTask task = new CollectStationTask(Station.FURNACE, station);
        TaskContext context = new TaskContext(c, h.getLevel());
        task.start(context);
        h.assertTrue(
                task.debugTargets().stream().anyMatch(target -> target.action() == DebugAction.COLLECT),
                "the station should begin as a collect target");
        task.tick(context);
        h.assertTrue(
                task.debugTargets().stream().anyMatch(target -> target.action() == DebugAction.BREAK),
                "taking the station back should change its target action to break");
        h.succeed();
    }

    private static net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnaceAt(
            GameTestHelper h, int x, int y, int z) {
        h.setBlock(x, y, z, Blocks.FURNACE);
        return (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity)
                h.getLevel().getBlockEntity(pos(h, x, y, z));
    }

    /**
     * A furnace another player repurposed while the batch cooked must not hand its result over as this batch's. The
     * wait loop re-reads the station before every collection and stops without taking or adding a single item.
     */
    @GameTest(maxTicks = 400)
    public void repurposedFurnaceStopsTheBatch(GameTestHelper h) {
        deck(h, 16, WAIT_DECK);
        int y = WAIT_DECK + 1;
        h.setBlock(4, y, 2, Blocks.FURNACE);
        BlockPos station = pos(h, 4, y, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, station), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 2));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:raw_copper", 2, Station.FURNACE, null, true, 60);
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity)
                h.getLevel().getBlockEntity(station);
        boolean[] repurposed = {false};
        h.succeedWhen(() -> {
            runner.tick();
            if (!repurposed[0] && furnace.getItem(0).is(Items.RAW_COPPER)) {
                // Another player clears the station and loads gold of their own.
                furnace.setItem(0, new ItemStack(Items.RAW_GOLD, 3));
                repurposed[0] = true;
            }
            h.assertTrue(repurposed[0], "waiting for the batch to load");
            h.assertTrue(
                    result.status != null && result.status != TaskStatus.RUNNING, "still running: " + result.summary);
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("no longer holds your batch"), "summary was " + result.summary);
            h.assertTrue(furnace.getItem(0).is(Items.RAW_GOLD), "the other player's input stays untouched");
            h.assertValueEqual(furnace.getItem(0).getCount(), 3, "the other player's input is untouched");
            h.assertTrue(furnace.getItem(2).isEmpty(), "nothing was taken from the station: " + furnace.getItem(2));
            h.assertValueEqual(c.inventory().countItem(Items.COPPER_INGOT), 0, "nothing was credited");
        });
    }

    /** A station holding more results than the batch has shares left is not this batch's to collect. */
    @GameTest(maxTicks = 400)
    public void excessResultsAreNotClaimed(GameTestHelper h) {
        deck(h, 16, WAIT_DECK);
        int y = WAIT_DECK + 1;
        h.setBlock(4, y, 2, Blocks.FURNACE);
        BlockPos station = pos(h, 4, y, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, station), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:raw_copper", 1, Station.FURNACE, null, true, 60);
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity)
                h.getLevel().getBlockEntity(station);
        boolean[] foreign = {false};
        h.succeedWhen(() -> {
            runner.tick();
            if (!foreign[0] && furnace.getItem(0).is(Items.RAW_COPPER)) {
                // Somebody else's two ingots sit in the result slot; this batch loaded a single raw copper.
                furnace.setItem(2, new ItemStack(Items.COPPER_INGOT, 2));
                foreign[0] = true;
            }
            h.assertTrue(foreign[0], "waiting for the batch to load");
            h.assertTrue(
                    result.status != null && result.status != TaskStatus.RUNNING, "still running: " + result.summary);
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.COPPER_INGOT), 0, "nothing was credited");
            h.assertTrue(furnace.getItem(2).is(Items.COPPER_INGOT), "the foreign ingots stay where they were");
            h.assertTrue(furnace.getItem(2).getCount() >= 2, "the foreign stack was not taken from");
        });
    }

    /** An empty furnace is not a lost batch: when the last share is already cooking there is nothing to seed. */
    @GameTest(maxTicks = 400)
    public void anEmptyInputSlotDoesNotStopTheLastShare(GameTestHelper h) {
        deck(h, 16, WAIT_DECK);
        int y = WAIT_DECK + 1;
        h.setBlock(4, y, 2, Blocks.FURNACE);
        BlockPos station = pos(h, 4, y, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, station), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner =
                smelt(c, result, "minecraft:raw_copper", 1, Station.FURNACE, null, false, 60 * 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.COPPER_INGOT), 1, "the single ingot was collected");
        });
    }

    /** A station whose access closed mid-batch stops the wait without touching it, and names the reason. */
    @GameTest(maxTicks = 400)
    public void lostAccessStopsTheWait(GameTestHelper h) {
        deck(h, 16, WAIT_DECK);
        int y = WAIT_DECK + 1;
        h.setBlock(4, y, 2, Blocks.FURNACE);
        BlockPos station = pos(h, 4, y, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, station), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 2));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        // A short wait limit: without the access re-check the batch would run to this limit and fail differently.
        ExecutionCoordinator runner = smelt(c, result, "minecraft:raw_copper", 2, Station.FURNACE, null, true, 60);
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity)
                h.getLevel().getBlockEntity(station);
        boolean[] closed = {false};
        h.succeedWhen(() -> {
            runner.tick();
            if (!closed[0] && furnace.getItem(0).is(Items.RAW_COPPER)) {
                // The batch is committed to the station: from here on the companion may no longer use it.
                c.hands().overrideProtection(station::equals);
                closed[0] = true;
            }
            h.assertTrue(closed[0], "waiting for the batch to load");
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("no longer holds your batch"), "summary was " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.COPPER_INGOT), 0, "nothing may be taken");
            // The station keeps cooking and holds its own result: the companion stopped before collecting anything,
            // and the second share is either cooking or already queued behind the first.
            h.assertTrue(
                    furnace.getItem(2).is(Items.COPPER_INGOT),
                    "the station keeps its own result: " + furnace.getItem(2));
            h.assertTrue(
                    furnace.getItem(0).is(Items.RAW_COPPER)
                            || furnace.getItem(2).getCount() == 2,
                    "the second share is cooking or queued: input=" + furnace.getItem(0) + " result="
                            + furnace.getItem(2));
            h.assertValueEqual(c.inventory().countItem(Items.COAL), 0, "the fuel stayed where it was put");
        });
    }

    /** An unloaded chunk is not an absent furnace: the job waits until the furnace can be seen again. */
    @GameTest(maxTicks = 40)
    public void anUnloadedFurnaceKeepsItsJob(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos far = h.absolutePos(new BlockPos(30_000, 2, 30_000));
        c.furnaceJobs()
                .add(new FurnaceJob(
                        far,
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "minecraft:iron_ore",
                        "minecraft:iron_ingot",
                        0,
                        false));
        java.util.List<String> notices = new java.util.ArrayList<>();
        c.furnaceJobs().tick(c, notices::add);
        h.assertValueEqual(c.furnaceJobs().all().size(), 1, "an unloaded chunk must not drop the job: " + notices);
        h.assertTrue(notices.isEmpty(), "an unloaded furnace is not news: " + notices);
        h.succeed();
    }

    @GameTest
    public void busyFurnaceIsNotFree(GameTestHelper h) {
        net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace = furnaceAt(h, 2, 2, 2);
        furnace.setItem(0, new ItemStack(Items.RAW_IRON));
        h.assertFalse(
                FurnaceSlots.isFreeFor(furnace, Items.RAW_COPPER, Items.COPPER_INGOT),
                "a furnace with someone's raw iron is busy");

        furnace.setItem(0, ItemStack.EMPTY);
        furnace.setItem(2, new ItemStack(Items.COPPER_INGOT));
        h.assertTrue(
                FurnaceSlots.isFreeFor(furnace, Items.RAW_COPPER, Items.COPPER_INGOT),
                "our own output in the result slot is fine");

        furnace.setItem(2, new ItemStack(Items.STONE));
        h.assertFalse(
                FurnaceSlots.isFreeFor(furnace, Items.RAW_COPPER, Items.COPPER_INGOT),
                "someone else's output makes the furnace busy");
        h.succeed();
    }

    @GameTest
    public void resultSlotAlmostFull(GameTestHelper h) {
        net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace = furnaceAt(h, 2, 2, 2);
        furnace.setItem(2, new ItemStack(Items.COPPER_INGOT, 62));
        int loaded = FurnaceSlots.load(furnace, new ItemStack(Items.RAW_COPPER, 5), new ItemStack(Items.COAL));
        h.assertValueEqual(loaded, 2, "only the room left in the result slot");
        h.assertValueEqual(furnace.getItem(0).getCount(), 2, "input loaded");
        h.assertTrue(furnace.getItem(1).is(Items.COAL), "fuel loaded");
        h.succeed();
    }

    @GameTest
    public void queuedInputCountsAgainstResultRoom(GameTestHelper h) {
        net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace = furnaceAt(h, 2, 2, 2);
        furnace.setItem(2, new ItemStack(Items.COPPER_INGOT, 60));
        furnace.setItem(0, new ItemStack(Items.RAW_COPPER, 3));
        int loaded = FurnaceSlots.load(furnace, new ItemStack(Items.RAW_COPPER, 5), new ItemStack(Items.COAL));
        h.assertValueEqual(loaded, 1, "only the one free result slot");
        h.assertValueEqual(furnace.getItem(0).getCount(), 4, "queued input plus the one loaded");
        h.succeed();
    }

    @GameTest(maxTicks = 400)
    public void watcherReportsFinished(GameTestHelper h) {
        net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace = furnaceAt(h, 2, 2, 2);
        BlockPos pos = pos(h, 2, 2, 2);
        furnace.setItem(0, new ItemStack(Items.RAW_GOLD));
        furnace.setItem(1, new ItemStack(Items.COAL));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        Result result = new Result();
        c.executionCoordinator().setEventSink(result);
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "minecraft:raw_gold",
                        "minecraft:gold_ingot",
                        1,
                        false));
        String expected =
                "the furnace at " + coords(pos) + " finished: 1 minecraft:gold_ingot ready (use collect_smelted)";
        h.succeedWhen(() -> h.assertTrue(result.notices.contains(expected), "notices: " + result.notices));
    }

    @GameTest(maxTicks = 600)
    public void watcherReportsOutOfFuel(GameTestHelper h) {
        net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace = furnaceAt(h, 2, 2, 2);
        BlockPos pos = pos(h, 2, 2, 2);
        furnace.setItem(0, new ItemStack(Items.KELP, 2));
        furnace.setItem(1, new ItemStack(Items.OAK_PLANKS));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        Result result = new Result();
        c.executionCoordinator().setEventSink(result);
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "minecraft:kelp",
                        "minecraft:dried_kelp",
                        2,
                        false));
        String expected = "the furnace at " + coords(pos) + " stopped: out of fuel, 1 minecraft:kelp left";
        h.succeedWhen(() -> h.assertTrue(result.notices.contains(expected), "notices: " + result.notices));
    }

    @GameTest(maxTicks = 100)
    public void watcherReportsGoneFurnace(GameTestHelper h) {
        furnaceAt(h, 2, 2, 2);
        BlockPos pos = pos(h, 2, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        Result result = new Result();
        c.executionCoordinator().setEventSink(result);
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "minecraft:raw_gold",
                        "minecraft:gold_ingot",
                        1,
                        false));
        h.setBlock(2, 2, 2, Blocks.AIR);
        String expected = "the furnace at " + coords(pos) + " is gone; the job for minecraft:gold_ingot was dropped";
        h.succeedWhen(() -> {
            h.assertTrue(result.notices.contains(expected), "notices: " + result.notices);
            h.assertTrue(
                    c.furnaceJobs().all().isEmpty(),
                    "the job should be dropped: " + c.furnaceJobs().all());
        });
    }

    private static final int GIVEN_DECK = 267;
    private static final int TAKEOVER_DECK = 267;
    private static final int NOPICK_DECK = 284;
    private static final int LAVA_DECK = 301;

    private static ExecutionCoordinator collect(CompanionEntity c, Result result, BlockPos target) {
        return runCollect(c, result, new CollectSmeltedTask(target));
    }

    private static ExecutionCoordinator runCollect(CompanionEntity c, Result result, CollectSmeltedTask task) {
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> false);
        runner.setEventSink(result);
        runner.start(task, "collect_smelted");
        return runner;
    }

    private static boolean resultReady(GameTestHelper h, BlockPos pos, net.minecraft.world.item.Item item) {
        return h.getLevel().getBlockEntity(pos)
                        instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace
                && furnace.getItem(2).is(item);
    }

    /** Fills every bag slot with one full stack, leaving no room for a station receipt. */
    private static void fillBag(CompanionEntity c, net.minecraft.world.item.Item item) {
        for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
            c.inventory().setItem(slot, new ItemStack(item, 64));
        }
    }

    private static AABB around(BlockPos pos) {
        Vec3 center = Vec3.atCenterOf(pos);
        return new AABB(center, center).inflate(8.0);
    }

    private static int groundEntities(GameTestHelper h, BlockPos pos) {
        return h.getLevel().getEntitiesOfClass(ItemEntity.class, around(pos)).size();
    }

    private static int groundCount(GameTestHelper h, BlockPos pos, net.minecraft.world.item.Item item) {
        return h.getLevel().getEntitiesOfClass(ItemEntity.class, around(pos)).stream()
                .filter(entity -> entity.getItem().is(item))
                .mapToInt(entity -> entity.getItem().getCount())
                .sum();
    }

    @GameTest(maxTicks = 900)
    public void loadThenCollect(GameTestHelper h) {
        deck(h, 16, COLLECT_DECK);
        h.setBlock(4, COLLECT_DECK + 1, 2, Blocks.FURNACE);
        h.setBlock(8, COLLECT_DECK + 1, 2, Blocks.FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, COLLECT_DECK + 1, 4);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, pos(h, 4, COLLECT_DECK + 1, 2)),
                "first furnace should be visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, pos(h, 8, COLLECT_DECK + 1, 2)),
                "second furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_GOLD, 2));
        c.inventory().addItem(new ItemStack(Items.COAL, 2));
        Result loaded = new Result();
        ExecutionCoordinator smelt = smelt(c, loaded, "minecraft:raw_gold", 2, Station.FURNACE, null, false, 20);
        Result collected = new Result();
        ExecutionCoordinator[] collector = {null};
        BlockPos first = pos(h, 4, COLLECT_DECK + 1, 2);
        BlockPos second = pos(h, 8, COLLECT_DECK + 1, 2);
        h.succeedWhen(() -> {
            if (collector[0] == null
                    && loaded.status == TaskStatus.SUCCESS
                    && resultReady(h, first, Items.GOLD_INGOT)
                    && resultReady(h, second, Items.GOLD_INGOT)) {
                collector[0] = collect(c, collected, null);
            }
            if (collector[0] != null) {
                collector[0].tick();
                h.assertTrue(
                        collected.status == TaskStatus.SUCCESS,
                        "collect not finished: " + collected.status + " " + collected.summary);
                h.assertValueEqual(collected.summary, "collected 2 minecraft:gold_ingot from 2 furnaces", "summary");
                h.assertTrue(
                        c.furnaceJobs().all().isEmpty(),
                        "jobs left: " + c.furnaceJobs().all());
            } else {
                smelt.tick();
                h.assertTrue(loaded.status == TaskStatus.SUCCESS, "load not finished: " + loaded.summary);
            }
        });
    }

    @GameTest(maxTicks = 400)
    public void collectFromGivenFurnace(GameTestHelper h) {
        deck(h, 16, GIVEN_DECK);
        var furnace =
                (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) furnaceAt(h, 4, GIVEN_DECK + 1, 2);
        BlockPos pos = pos(h, 4, GIVEN_DECK + 1, 2);
        furnace.setItem(2, new ItemStack(Items.COOKED_SALMON, 3));
        furnace.setItem(1, new ItemStack(Items.COAL));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, GIVEN_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "furnace should be visible");
        Result result = new Result();
        ExecutionCoordinator runner = collect(c, result, pos);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(result.summary, "collected 3 minecraft:cooked_salmon from 1 furnace", "summary");
            h.assertTrue(furnace.getItem(1).is(Items.COAL), "the fuel slot must stay untouched");
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_SALMON), 3, "cooked salmon");
        });
    }

    @GameTest
    public void collectNothingFails(GameTestHelper h) {
        deck(h, 16, GIVEN_DECK);
        furnaceAt(h, 4, GIVEN_DECK + 1, 2);
        BlockPos pos = pos(h, 4, GIVEN_DECK + 1, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, GIVEN_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "empty furnace should be visible");
        Result result = new Result();
        ExecutionCoordinator runner = collect(c, result, pos);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(result.summary, "no furnace with finished items nearby", "summary");
        });
    }

    /** A bag with no room leaves the whole result in the station: a receipt never turns into a ground drop. */
    @GameTest(maxTicks = 400)
    public void collectLeavesUnfittedResult(GameTestHelper h) {
        deck(h, 16, GIVEN_DECK);
        var furnace =
                (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) furnaceAt(h, 4, GIVEN_DECK + 1, 2);
        BlockPos pos = pos(h, 4, GIVEN_DECK + 1, 2);
        furnace.setItem(2, new ItemStack(Items.GOLD_INGOT, 2));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, GIVEN_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "furnace should be visible");
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "minecraft:raw_gold",
                        "minecraft:gold_ingot",
                        2,
                        false));
        fillBag(c, Items.STONE);
        Result result = new Result();
        ExecutionCoordinator runner = collect(c, result, pos);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    result.summary,
                    "your inventory is full; 2 minecraft:gold_ingot left in the furnace at " + coords(pos),
                    "summary");
            h.assertValueEqual(furnace.getItem(2).getCount(), 2, "the result stays in the furnace");
            h.assertValueEqual(c.inventory().countItem(Items.GOLD_INGOT), 0, "nothing entered the bag");
            h.assertValueEqual(c.furnaceJobs().all().size(), 1, "the job stays for a later trip");
            h.assertValueEqual(groundEntities(h, pos), 0, "no result may drop on the ground");
        });
    }

    /** One free item of room takes one ingot and leaves the other in the station, with a named blocker. */
    @GameTest(maxTicks = 400)
    public void collectKeepsTheShareThatFits(GameTestHelper h) {
        deck(h, 16, GIVEN_DECK);
        var furnace =
                (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) furnaceAt(h, 4, GIVEN_DECK + 1, 2);
        BlockPos pos = pos(h, 4, GIVEN_DECK + 1, 2);
        furnace.setItem(2, new ItemStack(Items.GOLD_INGOT, 2));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, GIVEN_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "furnace should be visible");
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "minecraft:raw_gold",
                        "minecraft:gold_ingot",
                        2,
                        false));
        fillBag(c, Items.STONE);
        c.inventory().setItem(0, new ItemStack(Items.GOLD_INGOT, 63));
        Result result = new Result();
        ExecutionCoordinator runner = collect(c, result, pos);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    result.summary,
                    "collected 1 minecraft:gold_ingot from 1 furnace; your inventory is full; "
                            + "1 minecraft:gold_ingot left in the furnace at " + coords(pos),
                    "summary");
            h.assertValueEqual(furnace.getItem(2).getCount(), 1, "the share that did not fit stays");
            h.assertValueEqual(c.inventory().countItem(Items.GOLD_INGOT), 64, "the bag keeps 63 + 1");
            h.assertValueEqual(c.furnaceJobs().all().size(), 1, "the job stays for a later trip");
            h.assertValueEqual(groundEntities(h, pos), 0, "no result may drop on the ground");
        });
    }

    /**
     * A collection started while the job is still cooking waits for the result instead of finishing empty. The scene
     * uses a smoker on its own deck height so a neighbouring test's furnace is outside the 64-block station search.
     */
    @GameTest(maxTicks = 900)
    public void collectWaitsForCookingJob(GameTestHelper h) {
        deck(h, 16, WAITING_COLLECT_DECK);
        int y = WAITING_COLLECT_DECK + 1;
        h.setBlock(4, y, 2, Blocks.SMOKER);
        BlockPos smoker = pos(h, 4, y, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, smoker), "smoker should be visible");
        c.inventory().addItem(new ItemStack(Items.BEEF, 2));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result loaded = new Result();
        ExecutionCoordinator smelt = smelt(c, loaded, "minecraft:beef", 2, Station.SMOKER, null, false, 20);
        Result collected = new Result();
        ExecutionCoordinator[] collector = {null};
        h.succeedWhen(() -> {
            if (collector[0] == null) {
                smelt.tick();
                h.assertTrue(
                        loaded.status == TaskStatus.SUCCESS,
                        "load not finished: " + loaded.status + " " + loaded.summary);
                h.assertValueEqual(
                        c.furnaceJobs().all().size(),
                        1,
                        "one job: " + c.furnaceJobs().all());
                h.assertFalse(resultReady(h, smoker, Items.COOKED_BEEF), "the smoker should still be cooking");
                collector[0] = collect(c, collected, smoker);
            } else {
                collector[0].tick();
            }
            h.assertTrue(
                    collected.status == TaskStatus.SUCCESS,
                    "collect not finished: " + collected.status + " " + collected.summary);
            h.assertValueEqual(collected.summary, "collected 2 minecraft:cooked_beef from 1 smoker", "summary");
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_BEEF), 2, "cooked beef");
        });
    }

    /** A job whose furnace was removed is a named blocker, not a silent empty collection. */
    @GameTest(maxTicks = 400)
    public void collectNamesGoneFurnace(GameTestHelper h) {
        deck(h, 16, GONE_COLLECT_DECK);
        int y = GONE_COLLECT_DECK + 1;
        h.setBlock(4, y, 2, Blocks.FURNACE);
        BlockPos furnace = pos(h, 4, y, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, furnace), "furnace should be visible");
        c.furnaceJobs()
                .add(new FurnaceJob(
                        furnace,
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "minecraft:raw_gold",
                        "minecraft:gold_ingot",
                        1,
                        false));
        Result collected = new Result();
        // The task records its target before the block is taken away, so the removal is seen on the next tick.
        ExecutionCoordinator collector = collect(c, collected, furnace);
        h.setBlock(4, y, 2, Blocks.AIR);
        h.succeedWhen(() -> {
            collector.tick();
            h.assertTrue(
                    collected.status == TaskStatus.FAILED,
                    "collect should fail: " + collected.status + " " + collected.summary);
            h.assertValueEqual(
                    collected.summary,
                    "the furnace at " + coords(furnace)
                            + " is gone; its job for minecraft:gold_ingot was not collected",
                    "summary");
        });
    }

    /**
     * A job is identified by its dimension and position: a job recorded in the nether at the same coordinates
     * neither replaces the overworld job nor is cleared with it, and the watcher only reads the local station.
     */
    @GameTest
    public void furnaceJobsKeepDimensionsApart(GameTestHelper h) {
        deck(h, 16, DIMENSION_DECK);
        int y = DIMENSION_DECK + 1;
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) furnaceAt(h, 4, y, 2);
        BlockPos pos = pos(h, 4, y, 2);
        furnace.setItem(2, new ItemStack(Items.GOLD_INGOT, 2));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 4);
        String here = h.getLevel().dimension().identifier().toString();
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos, here, Station.FURNACE, "minecraft:raw_gold", "minecraft:gold_ingot", 1, false));
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        "minecraft:the_nether",
                        Station.FURNACE,
                        "minecraft:raw_iron",
                        "minecraft:iron_ingot",
                        1,
                        false));
        h.assertValueEqual(
                c.furnaceJobs().all().size(),
                2,
                "both worlds keep their job: " + c.furnaceJobs().all());

        c.furnaceJobs().remove(here, pos);
        h.assertValueEqual(c.furnaceJobs().all().size(), 1, "removing one world's job must keep the other");
        h.assertValueEqual(c.furnaceJobs().all().get(0).dimension(), "minecraft:the_nether", "the nether job stays");

        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos, here, Station.FURNACE, "minecraft:raw_gold", "minecraft:gold_ingot", 1, false));
        java.util.List<String> notices = new java.util.ArrayList<>();
        c.furnaceJobs().tick(c, notices::add);
        h.assertValueEqual(
                notices,
                List.of("the furnace at " + coords(pos)
                        + " finished: 2 minecraft:gold_ingot ready (use collect_smelted)"),
                "one notice for the local job, none for the nether job");
        h.assertValueEqual(c.furnaceJobs().all().size(), 2, "the watcher must not drop the nether job");

        // The station kind at those coordinates changed: the watcher names it and drops that world's job only.
        h.setBlock(4, y, 2, Blocks.BLAST_FURNACE);
        java.util.List<String> replaced = new java.util.ArrayList<>();
        c.furnaceJobs().tick(c, replaced::add);
        h.assertValueEqual(
                replaced,
                List.of("the furnace at " + coords(pos) + " is no longer there; the job for minecraft:gold_ingot"
                        + " was dropped"),
                "a replaced station is named once");
        h.assertValueEqual(c.furnaceJobs().all().size(), 1, "the nether job survives the local replacement");
        h.succeed();
    }

    /**
     * The only remembered job is in another dimension and a stranger's furnace with a ready result sits at the
     * same coordinates here. The collection names the dimension and touches nothing: no pickup, no job removal.
     */
    @GameTest(maxTicks = 200)
    public void coordinateFreeCollectionLeavesOtherDimensionJobs(GameTestHelper h) {
        deck(h, 16, UNEXPECTED_DECK);
        int y = UNEXPECTED_DECK + 1;
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) furnaceAt(h, 12, y, 12);
        BlockPos pos = pos(h, 12, y, 12);
        furnace.setItem(2, new ItemStack(Items.COPPER_INGOT, 3));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "the local furnace should be visible");
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        "minecraft:the_nether",
                        Station.FURNACE,
                        "minecraft:raw_copper",
                        "minecraft:copper_ingot",
                        3,
                        false));
        Result result = new Result();
        ExecutionCoordinator collector = collect(c, result, (BlockPos) null);
        h.succeedWhen(() -> {
            collector.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    result.summary,
                    "the furnace at " + coords(pos)
                            + " is in another dimension; its job for minecraft:copper_ingot was not collected",
                    "summary");
            h.assertTrue(
                    furnace.getItem(2).is(Items.COPPER_INGOT)
                            && furnace.getItem(2).getCount() == 3,
                    "the local furnace must be untouched");
            h.assertValueEqual(c.inventory().countItem(Items.COPPER_INGOT), 0, "nothing collected");
            h.assertValueEqual(c.furnaceJobs().all().size(), 1, "the nether job stays remembered");
        });
    }

    /** A job that recorded a smoker whose block is now a furnace is a blocker, and the block stays untouched. */
    @GameTest(maxTicks = 200)
    public void collectionRejectsReplacedStation(GameTestHelper h) {
        deck(h, 16, REPLACED_DECK);
        int y = REPLACED_DECK + 1;
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) furnaceAt(h, 4, y, 2);
        BlockPos pos = pos(h, 4, y, 2);
        furnace.setItem(2, new ItemStack(Items.COOKED_BEEF, 2));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "the furnace should be visible");
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        h.getLevel().dimension().identifier().toString(),
                        Station.SMOKER,
                        "minecraft:beef",
                        "minecraft:cooked_beef",
                        2,
                        false));
        Result result = new Result();
        ExecutionCoordinator collector = collect(c, result, (BlockPos) null);
        h.succeedWhen(() -> {
            collector.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    result.summary,
                    "the smoker at " + coords(pos) + " is no longer there; its job for minecraft:cooked_beef"
                            + " was not collected",
                    "summary");
            h.assertTrue(furnace.getItem(2).is(Items.COOKED_BEEF), "the replaced station's contents must stay");
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_BEEF), 0, "nothing collected");
            h.assertTrue(
                    c.furnaceJobs().all().isEmpty(),
                    "the stale job is dropped: " + c.furnaceJobs().all());
        });
    }

    /** A local job is collected while a job in another world stays remembered and is named in the result. */
    @GameTest(maxTicks = 200)
    public void coordinateFreeCollectionReportsOtherDimensionJobs(GameTestHelper h) {
        deck(h, 16, REPLACED_DECK);
        int y = REPLACED_DECK + 1;
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) furnaceAt(h, 8, y, 8);
        BlockPos pos = pos(h, 8, y, 8);
        furnace.setItem(2, new ItemStack(Items.GOLD_INGOT, 2));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "the local furnace should be visible");
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "minecraft:raw_gold",
                        "minecraft:gold_ingot",
                        2,
                        false));
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        "minecraft:the_nether",
                        Station.FURNACE,
                        "minecraft:raw_iron",
                        "minecraft:iron_ingot",
                        2,
                        false));
        Result result = new Result();
        ExecutionCoordinator collector = collect(c, result, (BlockPos) null);
        h.succeedWhen(() -> {
            collector.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    result.summary,
                    "collected 2 minecraft:gold_ingot from 1 furnace; left 1 job in another dimension",
                    "summary");
            h.assertValueEqual(c.inventory().countItem(Items.GOLD_INGOT), 2, "the local job is collected");
            h.assertValueEqual(
                    c.furnaceJobs().all().size(),
                    1,
                    "the nether job stays: " + c.furnaceJobs().all());
            h.assertValueEqual(
                    c.furnaceJobs().all().get(0).dimension(), "minecraft:the_nether", "the nether job is kept");
        });
    }

    /** A result slot holding an unrelated item is not this job's output: the collection blocks and leaves it. */
    @GameTest(maxTicks = 200)
    public void collectionSkipsUnexpectedOutput(GameTestHelper h) {
        deck(h, 16, UNEXPECTED_DECK);
        int y = UNEXPECTED_DECK + 1;
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) furnaceAt(h, 4, y, 2);
        BlockPos pos = pos(h, 4, y, 2);
        furnace.setItem(2, new ItemStack(Items.GOLD_INGOT, 1));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "the furnace should be visible");
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "minecraft:raw_copper",
                        "minecraft:copper_ingot",
                        1,
                        false));
        Result result = new Result();
        ExecutionCoordinator collector = collect(c, result, (BlockPos) null);
        h.succeedWhen(() -> {
            collector.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    result.summary,
                    "the furnace at " + coords(pos) + " holds minecraft:gold_ingot, not the minecraft:copper_ingot"
                            + " it loaded; that job was not collected",
                    "summary");
            h.assertTrue(furnace.getItem(2).is(Items.GOLD_INGOT), "the stranger's result must stay");
            h.assertValueEqual(c.inventory().countItem(Items.GOLD_INGOT), 0, "nothing collected");
            h.assertTrue(
                    c.furnaceJobs().all().isEmpty(),
                    "the job is dropped: " + c.furnaceJobs().all());
        });
    }

    /**
     * The job resolved at start is no longer reachable once the companion has crossed a portal: the next tick
     * neither walks to those coordinates in the new world nor reads a same-coordinate block there, and the job
     * stays remembered.
     */
    @GameTest(maxTicks = 200)
    public void collectionStopsInAnotherDimension(GameTestHelper h) {
        deck(h, 16, REPLACED_DECK);
        int y = REPLACED_DECK + 1;
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity) furnaceAt(h, 12, y, 12);
        BlockPos pos = pos(h, 12, y, 12);
        furnace.setItem(2, new ItemStack(Items.GOLD_INGOT, 2));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "the furnace should be visible");
        c.furnaceJobs()
                .add(new FurnaceJob(
                        pos,
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "minecraft:raw_gold",
                        "minecraft:gold_ingot",
                        2,
                        false));
        CollectSmeltedTask task = new CollectSmeltedTask(null);
        task.start(new TaskContext(c, h.getLevel()));
        var nether = h.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
        h.assertTrue(nether != null, "the test server has a nether");
        TaskContext elsewhere = new TaskContext(c, nether);
        // The companion crossed a portal between the start and this tick.
        h.assertValueEqual(
                task.tick(elsewhere), TaskStatus.RUNNING, "the guard rejects the target before any movement");
        h.assertValueEqual(task.tick(elsewhere), TaskStatus.FAILED, "the collection ends with the named blocker");
        h.assertValueEqual(
                task.resultSummary(),
                "the furnace at " + coords(pos)
                        + " is in another dimension; its job for minecraft:gold_ingot was not collected",
                "summary");
        h.assertTrue(furnace.getItem(2).is(Items.GOLD_INGOT), "the local block must stay untouched");
        h.assertValueEqual(c.furnaceJobs().all().size(), 1, "the job stays remembered");
        h.succeed();
    }

    /** A batch the station cannot all take is a blocker with the exact quantity that never started. */
    @GameTest(maxTicks = 400)
    public void backgroundLoadReportsUnstarted(GameTestHelper h) {
        deck(h, 16, PARTIAL_LOAD_DECK);
        int y = PARTIAL_LOAD_DECK + 1;
        h.setBlock(4, y, 2, Blocks.SMOKER);
        BlockPos smoker = pos(h, 4, y, 2);
        var blockEntity = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity)
                h.getLevel().getBlockEntity(smoker);
        // Room for two more results only: the other three beef cannot be admitted at all.
        blockEntity.setItem(2, new ItemStack(Items.COOKED_BEEF, 62));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, smoker), "smoker should be visible");
        c.inventory().addItem(new ItemStack(Items.BEEF, 5));
        c.inventory().addItem(new ItemStack(Items.COAL, 2));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:beef", 5, Station.SMOKER, null, false, 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    result.summary,
                    "loaded 2 of 5 minecraft:beef in 1 smoker; 3 minecraft:beef not started: no room in the smoker",
                    "summary");
        });
    }

    @GameTest(maxTicks = 1600)
    public void placedFurnaceKeptUntilCollected(GameTestHelper h) {
        deck(h, 16, TAKEOVER_DECK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, TAKEOVER_DECK + 1, 2);
        c.inventory().addItem(new ItemStack(Items.FURNACE, 1));
        c.inventory().addItem(new ItemStack(Items.WOODEN_PICKAXE, 1));
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result loaded = new Result();
        ExecutionCoordinator smelt = smelt(c, loaded, "minecraft:raw_copper", 1, Station.FURNACE, null, false, 20);
        Result collected = new Result();
        ExecutionCoordinator[] collector = {null};
        h.succeedWhen(() -> {
            if (loaded.status == TaskStatus.SUCCESS && collector[0] == null) {
                h.assertTrue(!c.furnaceJobs().all().isEmpty(), "a job should exist");
                BlockPos furnacePos = c.furnaceJobs().all().get(0).pos();
                h.assertTrue(resultReady(h, furnacePos, Items.COPPER_INGOT), "waiting for the copper");
                collector[0] = collect(c, collected, null);
            }
            if (collector[0] != null) {
                collector[0].tick();
                h.assertTrue(
                        collected.status == TaskStatus.SUCCESS,
                        "collect not finished: " + collected.status + " " + collected.summary);
                h.assertValueEqual(c.inventory().countItem(Items.FURNACE), 1, "furnace item back");
                h.assertFalse(hasBlock(h, Blocks.FURNACE, 16, TAKEOVER_DECK), "the placed furnace should be gone");
            } else {
                smelt.tick();
                h.assertTrue(loaded.status == TaskStatus.SUCCESS, "load not finished: " + loaded.summary);
                h.assertTrue(hasBlock(h, Blocks.FURNACE, 16, TAKEOVER_DECK), "the placed furnace stays");
            }
        });
    }

    @GameTest(maxTicks = 1600)
    public void noPickaxeLeavesFurnace(GameTestHelper h) {
        deck(h, 16, NOPICK_DECK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, NOPICK_DECK + 1, 2);
        c.inventory().addItem(new ItemStack(Items.FURNACE, 1));
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner =
                smelt(c, result, "minecraft:raw_copper", 1, Station.FURNACE, null, false, 60 * 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("you have no pickaxe to pick it up"), "summary was " + result.summary);
            h.assertTrue(hasBlock(h, Blocks.FURNACE, 16, NOPICK_DECK), "the furnace must stay");
            h.assertTrue(c.furnaceJobs().all().isEmpty(), "a waited job leaves no furnace job");
        });
    }

    @GameTest(maxTicks = 1600)
    public void waitModeTakesBackPlacedFurnace(GameTestHelper h) {
        deck(h, 16, NOPICK_DECK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, NOPICK_DECK + 1, 2);
        c.inventory().addItem(new ItemStack(Items.FURNACE, 1));
        c.inventory().addItem(new ItemStack(Items.WOODEN_PICKAXE, 1));
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner =
                smelt(c, result, "minecraft:raw_copper", 1, Station.FURNACE, null, false, 60 * 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("and took it back"), "summary was " + result.summary);
            h.assertFalse(hasBlock(h, Blocks.FURNACE, 16, NOPICK_DECK), "the furnace should be taken back");
            h.assertValueEqual(c.inventory().countItem(Items.FURNACE), 1, "furnace item back");
            h.assertTrue(
                    result.notices.stream().noneMatch(text -> text.contains("is gone")),
                    "no gone notice: " + result.notices);
        });
    }

    @GameTest(maxTicks = 1600)
    public void lavaBucketReturnsEmptyBucket(GameTestHelper h) {
        deck(h, 16, LAVA_DECK);
        h.setBlock(4, LAVA_DECK + 1, 2, Blocks.FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, LAVA_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos(h, 4, LAVA_DECK + 1, 2)), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 1));
        c.inventory().addItem(new ItemStack(Items.LAVA_BUCKET, 1));
        Result result = new Result();
        ExecutionCoordinator runner =
                smelt(c, result, "minecraft:raw_copper", 1, Station.FURNACE, "minecraft:lava_bucket", false, 60 * 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.BUCKET), 1, "the empty bucket");
            h.assertValueEqual(c.inventory().countItem(Items.LAVA_BUCKET), 0, "lava buckets left");
        });
    }

    @GameTest(maxTicks = 1200)
    public void cookFoodCooksAllRaw(GameTestHelper h) {
        deck(h, 16, LOAD_DECK);
        h.setBlock(8, LOAD_DECK + 1, 2, Blocks.SMOKER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, LOAD_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos(h, 8, LOAD_DECK + 1, 2)), "smoker should be visible");
        c.inventory().addItem(new ItemStack(Items.CHICKEN, 1));
        c.inventory().addItem(new ItemStack(Items.RABBIT, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> false);
        runner.setEventSink(result);
        runner.start(new CookFoodTask(256, false, StationPolicy.AUTO, 60 * 20), "cook_food");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_CHICKEN), 1, "cooked chicken");
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_RABBIT), 1, "cooked rabbit");
        });
    }

    @GameTest
    public void cookFoodWithoutRawFood(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> false);
        runner.setEventSink(result);
        runner.start(new CookFoodTask(256, false, StationPolicy.AUTO, 60 * 20), "cook_food");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
        h.assertValueEqual(result.summary, "You (the companion) have no raw food", "summary");
        h.succeed();
    }

    private static boolean hasItem(CompanionEntity c, net.minecraft.world.item.Item item) {
        for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
            if (c.inventory().getItem(slot).is(item)) {
                return true;
            }
        }
        return c.getMainHandItem().is(item);
    }

    @GameTest(maxTicks = 600)
    public void waitsAndCollects(GameTestHelper h) {
        deck(h, 16, WAIT_DECK);
        h.setBlock(4, WAIT_DECK + 1, 2, Blocks.FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, WAIT_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos(h, 4, WAIT_DECK + 1, 2)), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner =
                smelt(c, result, "minecraft:raw_copper", 1, Station.FURNACE, null, false, 60 * 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.startsWith(
                            "smelted 1 minecraft:raw_copper into 1 minecraft:copper_ingot in 1 furnace"),
                    "summary was " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.COPPER_INGOT), 1, "copper ingots");
            h.assertTrue(c.furnaceJobs().all().isEmpty(), "a waited job leaves no furnace job");
        });
    }

    /** A bag that fills up after loading leaves the waited-out result in the station instead of dropping it. */
    @GameTest(maxTicks = 900)
    public void smeltWaitLeavesUnfittedResult(GameTestHelper h) {
        deck(h, 16, WAIT_DECK);
        h.setBlock(4, WAIT_DECK + 1, 2, Blocks.FURNACE);
        BlockPos pos = pos(h, 4, WAIT_DECK + 1, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, WAIT_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner =
                smelt(c, result, "minecraft:raw_copper", 1, Station.FURNACE, null, false, 60 * 20);
        boolean[] filled = {false};
        h.succeedWhen(() -> {
            runner.tick();
            var furnace = h.getLevel().getBlockEntity(pos)
                            instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity loaded
                    ? loaded
                    : null;
            if (!filled[0] && furnace != null && !furnace.getItem(0).isEmpty()) {
                // The job loaded its input and fuel; from here the bag has no room for its output.
                fillBag(c, Items.STONE);
                filled[0] = true;
            }
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    result.summary,
                    "your inventory is full; 1 minecraft:copper_ingot left in the furnace at " + coords(pos),
                    "summary");
            h.assertValueEqual(
                    furnace != null && furnace.getItem(2).is(Items.COPPER_INGOT)
                            ? furnace.getItem(2).getCount()
                            : 0,
                    1,
                    "the result stays in the furnace");
            h.assertValueEqual(c.inventory().countItem(Items.COPPER_INGOT), 0, "nothing entered the bag");
            h.assertValueEqual(groundEntities(h, pos), 0, "no result may drop on the ground");
        });
    }

    /** A reload while the batch waits resumes the same station and collects its output instead of loading again. */
    @GameTest(maxTicks = 1200)
    public void aWaitingBatchRestoresAndCollectsWithoutLoadingAgain(GameTestHelper h) {
        deck(h, 16, WAIT_DECK);
        h.setBlock(4, WAIT_DECK + 1, 2, Blocks.FURNACE);
        BlockPos pos = pos(h, 4, WAIT_DECK + 1, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, WAIT_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 2));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result first = new Result();
        ExecutionCoordinator loading =
                smelt(c, first, "minecraft:raw_copper", 2, Station.FURNACE, null, false, 60 * 20);
        String[] saved = {null};
        ExecutionCoordinator[] restored = {null};
        Result second = new Result();
        h.succeedWhen(() -> {
            if (saved[0] == null) {
                loading.tick();
                var furnace = h.getLevel().getBlockEntity(pos)
                                instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity loaded
                        ? loaded
                        : null;
                if (furnace != null && furnace.getItem(0).getCount() >= 1) {
                    // The batch is committed to the station: this is the only durable point of a smelt.
                    saved[0] = loading.persistenceTask().saveData();
                    h.assertTrue(saved[0] != null, "a waiting batch must expose a checkpoint");
                    loading.stop("reload");
                }
                return;
            }
            if (restored[0] == null) {
                var furnace = h.getLevel().getBlockEntity(pos)
                                instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity loaded
                        ? loaded
                        : null;
                h.assertTrue(furnace != null, "the furnace is still there");
                restored[0] = new ExecutionCoordinator(c, () -> 300, () -> false);
                restored[0].setEventSink(second);
                var task = dev.friendai.features.cooking.minecraft.task.CookingCheckpoints.smelt(
                                new dev.friendai.task.TaskState("smelt_items", saved[0]),
                                new TaskContext(c, (net.minecraft.server.level.ServerLevel) c.level()))
                        .orElseThrow();
                restored[0].start(task, "smelt_items");
                return;
            }
            restored[0].tick();
            h.assertTrue(
                    second.status == TaskStatus.SUCCESS,
                    "the restored batch must finish: " + second.status + " " + second.summary);
            h.assertValueEqual(c.inventory().countItem(Items.COPPER_INGOT), 2, "both ingots collected");
            h.assertValueEqual(c.inventory().countItem(Items.RAW_COPPER), 0, "nothing was loaded twice");
        });
    }

    @GameTest(maxTicks = 1200)
    public void campfireCooks(GameTestHelper h) {
        deck(h, 16, WAIT_DECK);
        h.setBlock(4, WAIT_DECK + 1, 2, Blocks.CAMPFIRE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, WAIT_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos(h, 4, WAIT_DECK + 1, 2)), "campfire should be visible");
        c.inventory().addItem(new ItemStack(Items.MUTTON, 2));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:mutton", 2, Station.CAMPFIRE, null, false, 60 * 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_MUTTON), 2, "cooked mutton");
            h.assertTrue(
                    c.furnaceJobs().all().isEmpty(),
                    "a campfire needs no furnace job: " + c.furnaceJobs().all());
            h.assertTrue(
                    result.notices.stream().noneMatch(text -> text.contains("is gone")),
                    "no gone notice: " + result.notices);
        });
    }

    /** A campfire counts only its own cooked output: unrelated drops at the companion's feet stay on the ground. */
    @GameTest(maxTicks = 1200)
    public void campfireIgnoresUnrelatedDrops(GameTestHelper h) {
        deck(h, 16, WAIT_DECK);
        h.setBlock(4, WAIT_DECK + 1, 2, Blocks.CAMPFIRE);
        BlockPos pos = pos(h, 4, WAIT_DECK + 1, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, WAIT_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "campfire should be visible");
        c.inventory().addItem(new ItemStack(Items.BEEF, 2));
        BlockPos feet = pos(h, 2, WAIT_DECK + 1, 2);
        ItemEntity gold = new ItemEntity(
                h.getLevel(),
                feet.getX() + 0.5,
                feet.getY() + 0.1,
                feet.getZ() + 0.5,
                new ItemStack(Items.GOLD_INGOT, 3));
        gold.setPickUpDelay(0);
        h.getLevel().addFreshEntity(gold);
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:beef", 2, Station.CAMPFIRE, null, false, 60 * 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.startsWith("smelted 2 minecraft:beef into 2 minecraft:cooked_beef in 1 campfire"),
                    "summary was " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_BEEF), 2, "cooked beef");
            h.assertValueEqual(c.inventory().countItem(Items.GOLD_INGOT), 0, "the gold must not be picked up");
            h.assertValueEqual(groundCount(h, feet, Items.GOLD_INGOT), 3, "the gold stays on the ground");
        });
    }

    @GameTest(maxTicks = 1200)
    public void outOfFuelWhileWaiting(GameTestHelper h) {
        deck(h, 16, WAIT_DECK);
        h.setBlock(4, WAIT_DECK + 1, 2, Blocks.FURNACE);
        BlockPos pos = pos(h, 4, WAIT_DECK + 1, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, WAIT_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.KELP, 2));
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 1));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:kelp", 2, Station.FURNACE, null, false, 60 * 20);
        String expected = "ran out of fuel; 1 minecraft:dried_kelp collected, "
                + "1 minecraft:kelp still in the furnace at " + coords(pos);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(result.summary, expected, "summary");
            h.assertValueEqual(c.inventory().countItem(Items.DRIED_KELP), 1, "dried kelp");
        });
    }

    @GameTest(maxTicks = 800)
    public void furnaceBrokenWhileWaiting(GameTestHelper h) {
        deck(h, 16, BROKEN_DECK);
        h.setBlock(4, BROKEN_DECK + 1, 2, Blocks.FURNACE);
        BlockPos pos = pos(h, 4, BROKEN_DECK + 1, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, BROKEN_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 2));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner =
                smelt(c, result, "minecraft:raw_copper", 2, Station.FURNACE, null, false, 60 * 20);
        boolean[] broken = {false};
        h.succeedWhen(() -> {
            runner.tick();
            if (!broken[0]
                    && h.getLevel().getBlockEntity(pos)
                            instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace
                    && !furnace.getItem(0).isEmpty()) {
                h.setBlock(4, BROKEN_DECK + 1, 2, Blocks.AIR);
                broken[0] = true;
            }
            h.assertTrue(broken[0], "waiting for the furnace to be loaded");
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    result.summary,
                    "the furnace at " + coords(pos) + " is gone; 0 minecraft:copper_ingot collected so far",
                    "summary");
        });
    }

    @GameTest(maxTicks = 1200)
    public void tagInputsSmeltedTypeByType(GameTestHelper h) {
        deck(h, 16, TAG_DECK);
        h.setBlock(4, TAG_DECK + 1, 2, Blocks.BLAST_FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, TAG_DECK + 1, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, pos(h, 4, TAG_DECK + 1, 2)), "blast furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.IRON_ORE, 1));
        c.inventory().addItem(new ItemStack(Items.DEEPSLATE_IRON_ORE, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 2));
        Result result = new Result();
        ExecutionCoordinator runner =
                smelt(c, result, "#minecraft:iron_ores", 2, Station.BLAST_FURNACE, null, false, 60 * 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.IRON_INGOT), 2, "iron ingots");
            h.assertTrue(
                    result.summary.startsWith("smelted 2 #minecraft:iron_ores into 2 minecraft:iron_ingot"),
                    "summary was " + result.summary);
        });
    }

    // Task 5: load-and-leave scenes live on their own decks, 24 blocks apart, so no test sees another's stations.
    // TODO 124 scenes use DIMENSION_DECK and the REPLACED/UNEXPECTED/REMOTE deck heights.
    private static final int LOAD_DECK = 4;
    private static final int BLAST_DECK = 4;
    private static final int SMOKER_DECK = -30;
    private static final int BUSY_DECK = -13;
    private static final int NOFUEL_DECK = 233;
    private static final int CRAFT_DECK = -30;
    private static final int CAMPFIRE_DECK = -13;
    private static final int WAIT_DECK = -47;
    private static final int TAG_DECK = -64;
    private static final int BROKEN_DECK = 233;
    private static final int COLLECT_DECK = 250;
    private static final int WAITING_COLLECT_DECK = 41;
    private static final int GONE_COLLECT_DECK = 171;
    private static final int DIMENSION_DECK = 209;
    private static final int REPLACED_DECK = 72;
    private static final int UNEXPECTED_DECK = 137;
    private static final int PARTIAL_LOAD_DECK = 106;
    private static final int OTHER_RESULT_DECK = 152;
    private static final int REQUESTED_RESULT_DECK = 169;

    private static void deck(GameTestHelper h, int size, int y) {
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                h.setBlock(x, y, z, Blocks.STONE);
                for (int above = y + 1; above <= y + 5; above++) {
                    h.setBlock(x, above, z, Blocks.AIR);
                }
            }
        }
    }

    private static boolean hasBlock(GameTestHelper h, net.minecraft.world.level.block.Block block, int size, int y) {
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                for (int scan = y; scan <= y + 3; scan++) {
                    if (h.getLevel()
                            .getBlockState(h.absolutePos(new BlockPos(x, scan, z)))
                            .is(block)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static ExecutionCoordinator smelt(
            CompanionEntity c,
            Result result,
            String item,
            int count,
            Station forced,
            String fuel,
            boolean forceWait,
            int waitLimitTicks) {
        return smelt(c, result, item, count, forced, fuel, forceWait, waitLimitTicks, CraftingTaskFactory.UNAVAILABLE);
    }

    private static ExecutionCoordinator smelt(
            CompanionEntity c,
            Result result,
            String item,
            int count,
            Station forced,
            String fuel,
            boolean forceWait,
            int waitLimitTicks,
            CraftingTaskFactory craftingTaskFactory) {
        return smelt(c, result, item, count, forced, fuel, forceWait, waitLimitTicks, craftingTaskFactory, null);
    }

    private static ExecutionCoordinator smelt(
            CompanionEntity c,
            Result result,
            String item,
            int count,
            Station forced,
            String fuel,
            boolean forceWait,
            int waitLimitTicks,
            CraftingTaskFactory craftingTaskFactory,
            String expectedOutput) {
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> false);
        runner.setEventSink(result);
        ItemMatcher input = ItemMatcher.parse(item).orElseThrow();
        ItemMatcher fuelMatcher = fuel == null ? null : ItemMatcher.parse(fuel).orElseThrow();
        runner.start(
                new SmeltTask(
                        input,
                        count,
                        forced,
                        fuelMatcher,
                        forceWait,
                        StationPolicy.AUTO,
                        waitLimitTicks,
                        craftingTaskFactory,
                        expectedOutput),
                "smelt_items");
        return runner;
    }

    @GameTest(maxTicks = 400)
    public void loadsTwoFurnaces(GameTestHelper h) {
        deck(h, 16, LOAD_DECK);
        h.setBlock(4, LOAD_DECK + 1, 2, Blocks.FURNACE);
        h.setBlock(8, LOAD_DECK + 1, 2, Blocks.FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, LOAD_DECK + 1, 4);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, pos(h, 4, LOAD_DECK + 1, 2)), "first furnace should be visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, pos(h, 8, LOAD_DECK + 1, 2)), "second furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_GOLD, 2));
        c.inventory().addItem(new ItemStack(Items.COAL, 2));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:raw_gold", 2, Station.FURNACE, null, false, 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.startsWith("loaded 2 furnaces with 2 minecraft:raw_gold, ready in about 10 s"),
                    "summary was " + result.summary);
            int loaded = 0;
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    var be = h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(x, LOAD_DECK + 1, z)));
                    if (be instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace
                            && furnace.getItem(0).is(Items.RAW_GOLD)) {
                        loaded += furnace.getItem(0).getCount();
                    }
                }
            }
            h.assertValueEqual(loaded, 2, "raw gold in the furnaces");
            h.assertValueEqual(c.furnaceJobs().all().size(), 2, "jobs");
        });
    }

    /**
     * Charcoal is made from logs, and a log is also cheap fallback fuel: the fuel pick must not spend the very batch it
     * is loading, or the furnace would debit one log and show it in both the input and the fuel slot.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void charcoalFuelNeverSpendsTheBatchItLoads(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 5);
        h.setBlock(4, 2, 5, Blocks.FURNACE);
        BlockPos furnacePos = pos(h, 4, 2, 5);
        h.assertTrue(GameTestSupport.observeVisible(h, c, furnacePos), "the furnace should be visible");
        // Three logs: two are the batch and one is genuine surplus fuel. The pick may only spend the third.
        c.inventory().addItem(new ItemStack(Items.OAK_LOG, 3));
        var picked =
                FuelPolicy.pick(c, h.getLevel(), furnacePos, 2 * 200, null, List.of(new ItemStack(Items.OAK_LOG, 2)));
        h.assertValueEqual(picked.stacks().size(), 1, "a surplus log is still usable: " + picked.stacks());
        h.assertValueEqual(picked.stacks().get(0).getCount(), 1, "but only the one the input did not claim");
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:oak_log", 2, Station.FURNACE, null, false, 60 * 20);
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity)
                h.getLevel().getBlockEntity(furnacePos);
        h.succeedWhen(() -> {
            runner.tick();

            if (result.status == null || result.status == TaskStatus.RUNNING) return;
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(furnace.getItem(0).getCount(), 2, "the batch went into the input slot whole");
            h.assertTrue(furnace.getItem(1).is(Items.OAK_LOG), "a log fuelled it: " + furnace.getItem(1));
            h.assertValueEqual(furnace.getItem(1).getCount(), 1, "only the surplus log was spent as fuel");
            h.assertValueEqual(
                    c.inventory().countItem(Items.OAK_LOG) + furnace.getItem(1).getCount(),
                    1,
                    "the two batch logs are in the input slot, not the fuel slot");
        });
    }

    /**
     * A station whose live recipe would turn the input into another item never receives it: the plan asked for
     * {@code iron_ingot}, and cooking the gold would spend the input on the wrong result.
     */
    @GameTest(maxTicks = 200)
    public void aStationWithAnotherResultLeavesTheInputAlone(GameTestHelper h) {
        deck(h, 16, OTHER_RESULT_DECK);
        var furnace = furnaceAt(h, 4, OTHER_RESULT_DECK + 1, 2);
        BlockPos station = pos(h, 4, OTHER_RESULT_DECK + 1, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, OTHER_RESULT_DECK + 1, 4);
        h.assertTrue(GameTestSupport.observeVisible(h, c, station), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_GOLD, 2));
        c.inventory().addItem(new ItemStack(Items.COAL, 2));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(
                c,
                result,
                "minecraft:raw_gold",
                2,
                Station.FURNACE,
                null,
                false,
                20,
                CraftingTaskFactory.UNAVAILABLE,
                "minecraft:iron_ingot");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    result.summary,
                    "minecraft:raw_gold would cook into minecraft:gold_ingot here, not minecraft:iron_ingot",
                    "summary");
            h.assertValueEqual(furnace.getItem(0).getCount(), 0, "nothing may be loaded");
            h.assertValueEqual(c.inventory().countItem(Items.RAW_GOLD), 2, "the input stays in the bag");
            h.assertValueEqual(c.furnaceJobs().all().size(), 0, "no job may be created");
        });
    }

    /** The recipe the plan chose still loads the station and keeps the input it spent. */
    @GameTest(maxTicks = 400)
    public void theRequestedResultStillLoads(GameTestHelper h) {
        deck(h, 16, REQUESTED_RESULT_DECK);
        var furnace = furnaceAt(h, 4, REQUESTED_RESULT_DECK + 1, 2);
        BlockPos station = pos(h, 4, REQUESTED_RESULT_DECK + 1, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, REQUESTED_RESULT_DECK + 1, 4);
        h.assertTrue(GameTestSupport.observeVisible(h, c, station), "furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_GOLD, 2));
        c.inventory().addItem(new ItemStack(Items.COAL, 2));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(
                c,
                result,
                "minecraft:raw_gold",
                2,
                Station.FURNACE,
                null,
                false,
                20,
                CraftingTaskFactory.UNAVAILABLE,
                "minecraft:gold_ingot");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(furnace.getItem(0).getCount(), 2, "the batch was loaded");
            h.assertValueEqual(c.inventory().countItem(Items.RAW_GOLD), 0, "the bag gave up the input");
            h.assertValueEqual(c.furnaceJobs().all().size(), 1, "one job");
        });
    }

    @GameTest(maxTicks = 400)
    public void blastFurnacePreferredForOre(GameTestHelper h) {
        deck(h, 16, BLAST_DECK);
        h.setBlock(4, BLAST_DECK + 1, 2, Blocks.FURNACE);
        h.setBlock(8, BLAST_DECK + 1, 2, Blocks.BLAST_FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, BLAST_DECK + 1, 4);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos(h, 4, BLAST_DECK + 1, 2)), "furnace should be visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, pos(h, 8, BLAST_DECK + 1, 2)), "blast furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_GOLD, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:raw_gold", 1, null, null, false, 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("blast furnace"), "summary was " + result.summary);
        });
    }

    @GameTest(maxTicks = 400)
    public void smokerPreferredForFood(GameTestHelper h) {
        deck(h, 16, SMOKER_DECK);
        h.setBlock(4, SMOKER_DECK + 1, 2, Blocks.FURNACE);
        h.setBlock(8, SMOKER_DECK + 1, 2, Blocks.SMOKER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, SMOKER_DECK + 1, 4);
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos(h, 4, SMOKER_DECK + 1, 2)), "furnace should be visible");
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos(h, 8, SMOKER_DECK + 1, 2)), "smoker should be visible");
        c.inventory().addItem(new ItemStack(Items.COD, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:cod", 1, null, null, false, 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("smoker"), "summary was " + result.summary);
        });
    }

    @GameTest(maxTicks = 400)
    public void busyFurnaceSkipped(GameTestHelper h) {
        deck(h, 16, BUSY_DECK);
        h.setBlock(4, BUSY_DECK + 1, 2, Blocks.FURNACE);
        h.setBlock(8, BUSY_DECK + 1, 2, Blocks.FURNACE);
        var busy = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity)
                h.getLevel().getBlockEntity(pos(h, 4, BUSY_DECK + 1, 2));
        busy.setItem(0, new ItemStack(Items.RAW_IRON));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, BUSY_DECK + 1, 4);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, pos(h, 4, BUSY_DECK + 1, 2)), "busy furnace should be visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, pos(h, 8, BUSY_DECK + 1, 2)), "free furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:raw_copper", 1, Station.FURNACE, null, false, 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(busy.getItem(0).is(Items.RAW_IRON), "the busy furnace must be untouched");
            h.assertValueEqual(c.furnaceJobs().all().size(), 1, "one job");
        });
    }

    @GameTest
    public void nothingToSmeltFails(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:raw_copper", 1, Station.FURNACE, null, false, 20);
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
        h.assertValueEqual(result.summary, "You (the companion) don't have minecraft:raw_copper", "summary");
        h.succeed();
    }

    @GameTest
    public void notSmeltableFails(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.DIRT));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:dirt", 1, null, null, false, 20);
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
        h.assertValueEqual(result.summary, "minecraft:dirt can't be smelted or cooked", "summary");
        h.succeed();
    }

    @GameTest(maxTicks = 400)
    public void noAllowedFuelFails(GameTestHelper h) {
        deck(h, 16, NOFUEL_DECK);
        h.setBlock(4, NOFUEL_DECK + 1, 2, Blocks.BLAST_FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, NOFUEL_DECK + 1, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, pos(h, 4, NOFUEL_DECK + 1, 2)), "blast furnace should be visible");
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 1));
        c.inventory().addItem(new ItemStack(Items.OAK_BOAT));
        Result result = new Result();
        ExecutionCoordinator runner =
                smelt(c, result, "minecraft:raw_copper", 1, Station.BLAST_FURNACE, null, false, 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(result.summary, "You (the companion) have no fuel you are allowed to burn", "summary");
        });
    }

    @GameTest(maxTicks = 1600)
    public void craftsFurnaceWhenNoneAround(GameTestHelper h) {
        deck(h, 16, CRAFT_DECK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, CRAFT_DECK + 1, 2);
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 8));
        c.inventory().addItem(new ItemStack(Items.OAK_LOG, 3));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(
                c,
                result,
                "minecraft:raw_copper",
                1,
                Station.FURNACE,
                null,
                false,
                20,
                new MinecraftObtainSubtaskFactory());
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(hasBlock(h, Blocks.FURNACE, 16, CRAFT_DECK), "a furnace should have been placed");
            boolean loaded = false;
            for (int x = 0; x < 16 && !loaded; x++) {
                for (int z = 0; z < 16 && !loaded; z++) {
                    var be = h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(x, CRAFT_DECK + 1, z)));
                    loaded = be instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace
                            && furnace.getItem(0).is(Items.RAW_COPPER);
                }
            }
            h.assertTrue(loaded, "the raw copper should be in the placed furnace");
        });
    }

    @GameTest(maxTicks = 400)
    public void longCampfireJobRefused(GameTestHelper h) {
        deck(h, 16, CAMPFIRE_DECK);
        h.setBlock(6, CAMPFIRE_DECK + 1, 2, Blocks.CAMPFIRE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, CAMPFIRE_DECK + 1, 2);
        c.inventory().addItem(new ItemStack(Items.PORKCHOP, 5));
        Result result = new Result();
        ExecutionCoordinator runner = smelt(c, result, "minecraft:porkchop", 5, Station.CAMPFIRE, null, false, 20);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    result.summary,
                    "that would take too long on a campfire; ask your owner whether to wait or use a furnace",
                    "summary");
        });
    }

    private static List<Recipe> cookingFrom(GameTestHelper h, String item) {
        return RecipeIndex.of(h.getLevel()).cookingFrom(item);
    }

    private static Recipe station(GameTestHelper h, String input, Station station) {
        return cookingFrom(h, input).stream()
                .filter(recipe -> recipe.station() == station)
                .findFirst()
                .orElseThrow(() ->
                        new AssertionError("no " + station + " recipe for " + input + ": " + cookingFrom(h, input)));
    }

    private static BlockPos pos(GameTestHelper h, int x, int y, int z) {
        return h.absolutePos(new BlockPos(x, y, z));
    }

    @GameTest
    public void indexHasCookingRecipes(GameTestHelper h) {
        Recipe furnace = station(h, "minecraft:raw_iron", Station.FURNACE);
        h.assertValueEqual(furnace.output(), "minecraft:iron_ingot", "furnace output");
        h.assertValueEqual(furnace.cookTicks(), 200, "furnace cook time");
        h.assertValueEqual(furnace.ingredients().size(), 1, "furnace ingredient count");

        Recipe blasting = station(h, "minecraft:raw_iron", Station.BLAST_FURNACE);
        h.assertValueEqual(blasting.output(), "minecraft:iron_ingot", "blast furnace output");
        h.assertValueEqual(blasting.cookTicks(), 200, "blast furnace cook time");

        station(h, "minecraft:beef", Station.SMOKER);
        station(h, "minecraft:beef", Station.CAMPFIRE);
        h.succeed();
    }

    @GameTest
    public void burnTicksFromComponent(GameTestHelper h) {
        BlockPos furnace = pos(h, 2, 2, 2);
        h.assertValueEqual(FuelPolicy.burnTicks(h.getLevel(), furnace, new ItemStack(Items.COAL)), 1600, "coal");
        h.assertValueEqual(FuelPolicy.burnTicks(h.getLevel(), furnace, new ItemStack(Items.STICK)), 100, "stick");
        h.assertValueEqual(
                FuelPolicy.burnTicks(h.getLevel(), furnace, new ItemStack(Items.OAK_PLANKS)), 300, "oak planks");
        h.assertFalse(FuelPolicy.isFuel(new ItemStack(Items.DIRT)), "dirt is not a fuel");
        h.succeed();
    }

    @GameTest
    public void fuelPickPrefersCheapOrder(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 4));
        c.inventory().addItem(new ItemStack(Items.COAL));
        c.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        BlockPos furnace = pos(h, 4, 2, 4);

        FuelPolicy.FuelPick coal = FuelPolicy.pick(c, h.getLevel(), furnace, 400, null);
        h.assertValueEqual(coal.stacks().size(), 1, "one pick");
        h.assertTrue(coal.stacks().get(0).is(Items.COAL), "coal is preferred: " + coal.stacks());
        h.assertValueEqual(coal.stacks().get(0).getCount(), 1, "one coal covers 400 ticks");
        h.assertTrue(coal.ticksCovered() >= 400, "ticks covered: " + coal.ticksCovered());

        c.inventory().clearContent();
        c.inventory().addItem(new ItemStack(Items.STICK, 4));
        c.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        FuelPolicy.FuelPick sticks = FuelPolicy.pick(c, h.getLevel(), furnace, 400, null);
        h.assertValueEqual(sticks.stacks().size(), 1, "one pick");
        h.assertTrue(sticks.stacks().get(0).is(Items.STICK), "sticks: " + sticks.stacks());
        h.assertValueEqual(sticks.stacks().get(0).getCount(), 4, "four sticks");
        h.assertTrue(
                sticks.stacks().stream().noneMatch(stack -> stack.is(Items.IRON_PICKAXE)),
                "a tool is never picked: " + sticks.stacks());
        h.succeed();
    }

    @GameTest
    public void fuelPickUsesOneType(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 10));
        BlockPos furnace = pos(h, 4, 2, 4);

        FuelPolicy.FuelPick pick = FuelPolicy.pick(c, h.getLevel(), furnace, 12_800, null);
        h.assertValueEqual(pick.stacks().size(), 1, "a furnace burns one fuel type at a time: " + pick.stacks());
        h.assertTrue(pick.stacks().get(0).is(Items.COAL), "coal wins the priority: " + pick.stacks());
        h.succeed();
    }

    @GameTest
    public void fuelPickExplicit(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.OAK_BOAT));
        BlockPos furnace = pos(h, 4, 2, 4);

        FuelPolicy.FuelPick none = FuelPolicy.pick(c, h.getLevel(), furnace, 400, null);
        h.assertTrue(none.stacks().isEmpty(), "a boat is not a cheap fuel: " + none.stacks());

        ItemMatcher boat = ItemMatcher.parse("minecraft:oak_boat").orElseThrow();
        FuelPolicy.FuelPick explicit = FuelPolicy.pick(c, h.getLevel(), furnace, 400, boat);
        h.assertValueEqual(explicit.stacks().size(), 1, "one pick");
        h.assertTrue(explicit.stacks().get(0).is(Items.OAK_BOAT), "the explicit boat: " + explicit.stacks());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void campfireStationMatchesLitCampfireOnly(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 2, Blocks.CAMPFIRE);
        BlockPos campfire = pos(h, 6, 2, 2);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, companion, campfire), "lit campfire should be visible");
        h.assertValueEqual(Stations.nearby(companion, Station.CAMPFIRE), Optional.of(campfire), "the lit campfire");
        h.setBlock(
                6,
                2,
                2,
                Blocks.CAMPFIRE.defaultBlockState().setValue(net.minecraft.world.level.block.CampfireBlock.LIT, false));
        // Batches share one structure position, so a campfire another test left behind can sit within the search
        // radius: assert that this campfire is not found, not that no campfire is found anywhere.
        h.assertTrue(
                Stations.nearby(companion, Station.CAMPFIRE)
                        .filter(campfire::equals)
                        .isEmpty(),
                "an unlit campfire is not usable");
        h.succeed();
    }
}
