package dev.friendai.test;

import com.google.gson.JsonParser;
import dev.friendai.debug.DebugAction;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.inventory.minecraft.task.PickupItemsTask;
import dev.friendai.features.memory.minecraft.tool.MemoryAccess;
import dev.friendai.features.mining.MiningBounds;
import dev.friendai.features.mining.minecraft.mining.BlockFilter;
import dev.friendai.features.mining.minecraft.mining.MiningSession;
import dev.friendai.features.mining.minecraft.mining.SoftCover;
import dev.friendai.features.mining.minecraft.task.MineBlockAtTask;
import dev.friendai.features.mining.minecraft.task.MineBlocksTask;
import dev.friendai.server.agent.tools.FriendaiTools;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BlockBreaker;
import dev.friendai.world.block.BlockMatcher;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public class MineBlocksTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void explorationWaitsForTheLanding(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = 0; y <= 2; y++) h.setBlock(x, y, z, Blocks.STONE);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 6, 2);
        MiningSession session =
                new MiningSession(c, new MiningBounds(new dev.friendai.foundation.spatial.Node(2, 6, 2), 16), 24, 200);
        session.explore(1, 0);
        TaskContext context = new TaskContext(c, h.getLevel());
        h.assertTrue(
                session.tick(context) == MiningSession.State.WORKING, "an airborne exploration must wait, not plan");
        h.assertTrue(
                session.phase().equals("settle"), "the wait must be visible as the settle phase: " + session.phase());
        h.succeed();
    }

    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary;

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {}
    }

    private static ExecutionCoordinator runner(CompanionEntity c, Result result) {
        ExecutionCoordinator r = new ExecutionCoordinator(c, () -> 300, () -> false);
        r.setEventSink(result);
        return r;
    }

    private static MineBlocksTask mine(String block, int count) {
        return new MineBlocksTask(BlockMatcher.parse(block).orElseThrow(), count, 32);
    }

    private static int countBlocks(GameTestHelper h, Block block, BlockPos... positions) {
        int n = 0;
        for (BlockPos p : positions) {
            if (h.getLevel().getBlockState(h.absolutePos(p)).is(block)) {
                n++;
            }
        }
        return n;
    }

    private static final BlockPos[] LOGS = {
        new BlockPos(6, 2, 2),
        new BlockPos(6, 3, 2),
        new BlockPos(6, 2, 4),
        new BlockPos(8, 2, 2),
        new BlockPos(8, 2, 5)
    };

    private static void placeLogs(GameTestHelper h, int n, Block block) {
        for (int i = 0; i < n; i++) {
            h.setBlock(LOGS[i], block);
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void veinWorkSetIncludesAllSixVisibleOreBlocks(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        c.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        java.util.List<BlockPos> vein = new java.util.ArrayList<>();
        for (int z = 2; z < 8; z++) {
            BlockPos pos = new BlockPos(6, 2, z);
            h.setBlock(pos, Blocks.COAL_ORE);
            BlockPos absolute = h.absolutePos(pos);
            h.assertTrue(GameTestSupport.observeVisible(h, c, absolute), "ore should be visible at " + pos);
            vein.add(absolute);
        }
        MineBlocksTask task = mine("minecraft:coal_ore", 6);
        ExecutionCoordinator runner = runner(c, new Result());
        runner.start(task, "mine_blocks");
        runner.tick();
        var work = task.debugWorkSets().getFirst();
        h.assertValueEqual(work.total(), 6, "vein work-set total");
        h.assertTrue(
                vein.stream()
                        .allMatch(pos -> work.cells().stream()
                                .anyMatch(cell ->
                                        cell.x() == pos.getX() && cell.y() == pos.getY() && cell.z() == pos.getZ())),
                "work set should include all planned vein blocks: " + work.cells());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void minesRequestedLogs(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos[] targets = {
            new BlockPos(5, 2, 3),
            new BlockPos(4, 2, 8),
            new BlockPos(8, 2, 5),
            new BlockPos(10, 2, 9),
            new BlockPos(11, 2, 2)
        };
        for (BlockPos target : targets) h.setBlock(target, Blocks.ACACIA_LOG);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        for (BlockPos relative : new BlockPos[] {targets[0], targets[1], targets[2]}) {
            h.assertTrue(
                    GameTestSupport.observeVisible(h, c, h.absolutePos(relative)),
                    "requested log should be directly visible at " + relative);
        }
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("#minecraft:acacia_logs", 3), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    c.inventory().countItem(Items.ACACIA_LOG) >= 3,
                    "logs collected: " + c.inventory().countItem(Items.ACACIA_LOG));
            h.assertTrue(
                    countBlocks(h, Blocks.ACACIA_LOG, targets) == 2,
                    "logs left: " + countBlocks(h, Blocks.ACACIA_LOG, targets));
        });
    }

    /** A badlands floor: red sand over the stone platform, so every target here stands on or beside a falling block. */
    private static void redSandFloor(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) h.setBlock(x, 2, z, Blocks.RED_SAND);
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void minesDeadBushesStandingOnRedSand(GameTestHelper h) {
        redSandFloor(h);
        BlockPos[] bushes = {new BlockPos(6, 3, 3), new BlockPos(9, 3, 6), new BlockPos(4, 3, 9)};
        for (BlockPos bush : bushes) h.setBlock(bush, Blocks.DEAD_BUSH);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 3, 2);
        c.setOwner(java.util.UUID.randomUUID());
        for (BlockPos bush : bushes) {
            h.assertTrue(
                    GameTestSupport.observeVisible(h, c, h.absolutePos(bush)), "bush should be visible at " + bush);
        }
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:dead_bush", 2), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    countBlocks(h, Blocks.DEAD_BUSH, bushes) == 1,
                    "bushes left: " + countBlocks(h, Blocks.DEAD_BUSH, bushes));
        });
    }

    /**
     * A live session: "break that cactus near us" sat in the approach phase for minutes with no path. A cactus hurts
     * whoever stands against it, so the cells beside it are no stance, but it is broken from reach like any block.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void minesATwoBlockCactusStandingOnSand(GameTestHelper h) {
        redSandFloor(h);
        BlockPos base = new BlockPos(8, 3, 7);
        h.setBlock(base, Blocks.CACTUS);
        h.setBlock(base.above(), Blocks.CACTUS);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 3, 2);
        c.setOwner(java.util.UUID.randomUUID());
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(base)), "cactus should be visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:cactus", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertFalse(h.getBlockState(base).is(Blocks.CACTUS), "the cactus still stands");
            h.assertTrue(c.isAlive() && c.getHealth() > 10, "health " + c.getHealth());
        });
    }

    /**
     * "Break the cactus near us" right after a summon: nothing had been seen yet, so the job went searching and broke a
     * wild cactus far away instead of the one beside the owner. One deliberate look now finds the visible one first.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900, environment = "friendai-gametest:mine_visible_fresh")
    public void aFreshCompanionMinesTheVisibleBlockBeforeSearching(GameTestHelper h) {
        redSandFloor(h);
        BlockPos base = new BlockPos(6, 3, 2);
        h.setBlock(base, Blocks.CACTUS);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 3, 2);
        c.setOwner(java.util.UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:cactus").orElseThrow(), 1, 8), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertFalse(h.getBlockState(base).is(Blocks.CACTUS), "the cactus in view still stands");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void focusedLookRespectsTheRequestedRadius(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos sand = new BlockPos(8, 2, 3);
        h.setBlock(sand, Blocks.MOSS_BLOCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MineBlocksTask(BlockMatcher.parse("minecraft:moss_block").orElseThrow(), 1, 4), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(h.getBlockState(sand).is(Blocks.MOSS_BLOCK), "the block outside the order must remain");
        });
    }

    /**
     * "Clear this sand away" and "pick the flowers" name no number: the job takes every matching block in view and
     * succeeds when none is left, instead of stopping after the one block a cautious count asked for.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1500)
    public void allNearbyTakesEveryBlockInViewAndSucceeds(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos[] pile = {new BlockPos(6, 2, 3), new BlockPos(8, 2, 5), new BlockPos(5, 2, 7)};
        for (BlockPos sand : pile) h.setBlock(sand, Blocks.HAY_BLOCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        for (BlockPos block : pile) {
            h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(block)), "hay must be visible: " + block);
        }
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MineBlocksTask(BlockMatcher.parse("minecraft:hay_block").orElseThrow(), 64, 8).allNearby(),
                "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(countBlocks(h, Blocks.HAY_BLOCK, pile), 0, "blocks left");
            h.assertTrue(result.summary.startsWith("mined 3 minecraft:hay_block"), "summary was " + result.summary);
        });
    }

    /** A job that asked for one block of a pile says how many are still in view, so the pile is not taken for gone. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void aFinishedCountSaysHowManyMoreAreInView(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos[] pile = {new BlockPos(6, 2, 3), new BlockPos(8, 2, 5), new BlockPos(5, 2, 7)};
        for (BlockPos sand : pile) h.setBlock(sand, Blocks.DRIED_KELP_BLOCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        for (BlockPos block : pile) {
            h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(block)), "kelp must be visible: " + block);
        }
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MineBlocksTask(
                        BlockMatcher.parse("minecraft:dried_kelp_block").orElseThrow(), 1, 8),
                "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.startsWith("mined 1 minecraft:dried_kelp_block; 2 more in view"),
                    "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void minesRedSandOutOfTheFloor(GameTestHelper h) {
        redSandFloor(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 3, 2);
        c.setOwner(java.util.UUID.randomUUID());
        for (BlockPos sand : new BlockPos[] {new BlockPos(5, 2, 2), new BlockPos(6, 2, 3), new BlockPos(5, 2, 5)}) {
            h.assertTrue(
                    GameTestSupport.observeVisible(h, c, h.absolutePos(sand)), "sand should be visible at " + sand);
        }
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:red_sand", 2), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    c.inventory().countItem(Items.RED_SAND) >= 2,
                    "sand collected: " + c.inventory().countItem(Items.RED_SAND));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void minesAnOreWithGravelBesideAndAboveIt(GameTestHelper h) {
        redSandFloor(h);
        BlockPos ore = new BlockPos(6, 3, 3);
        h.setBlock(ore, Blocks.NETHER_QUARTZ_ORE);
        h.setBlock(ore.east(), Blocks.GRAVEL);
        h.setBlock(ore.above(), Blocks.GRAVEL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 3, 2);
        c.setOwner(java.util.UUID.randomUUID());
        c.inventory().addItem(Items.WOODEN_PICKAXE.getDefaultInstance());
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(ore)), "ore should be visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:nether_quartz_ore", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    !h.getLevel().getBlockState(h.absolutePos(ore)).is(Blocks.NETHER_QUARTZ_ORE),
                    "the ore must be gone; the gravel above may have dropped into its cell");
            h.assertTrue(c.isAlive() && !c.isInWall(), "the companion must not be buried by the gravel");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void partialWhenNotEnough(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        placeLogs(h, 2, Blocks.BIRCH_LOG);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(LOGS[0])), "birch log should be visible");
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(LOGS[1])), "upper birch log should be visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:birch_log", 5), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished");
            h.assertTrue(result.summary.startsWith("mined 2 of 5"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void failsWhenNoneNearby(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:spruce_log", 3), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished");
            h.assertTrue(
                    result.summary.equals("no minecraft:spruce_log observed or remembered nearby; "
                            + "use search_resource to search for it, or look_around for a visible exposure"),
                    "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void skipsUnbreakable(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos bedrock = new BlockPos(4, 2, 2);
        h.setBlock(bedrock, Blocks.BEDROCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(bedrock)), "bedrock should be visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:bedrock", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished");
            h.assertTrue(
                    result.summary.equals("no minecraft:bedrock observed or remembered nearby; "
                            + "use search_resource to search for it, or look_around for a visible exposure"),
                    "summary was " + result.summary);
            h.assertTrue(countBlocks(h, Blocks.BEDROCK, bedrock) == 1, "bedrock must stay");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aBlockWhoseDropNeedsAMissingToolIsNotBroken(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos stone = new BlockPos(4, 2, 2);
        h.setBlock(stone, Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(stone)), "stone should be visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        // The acquisition job asks for a harvestable target: a block it cannot harvest is not mined at all.
        runner.start(
                new MineBlocksTask(
                        new BlockFilter(BlockMatcher.parse("minecraft:stone").orElseThrow(), List.of()),
                        1,
                        32,
                        null,
                        true,
                        false,
                        true,
                        null,
                        0),
                "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.startsWith("no suitable tool to collect minecraft:stone"),
                    "summary was " + result.summary);
            h.assertTrue(countBlocks(h, Blocks.STONE, stone) == 1, "stone was broken without a tool");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void equipsBestTool(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(4, 2, 2, Blocks.JUNGLE_LOG);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(4, 2, 2))),
                "jungle log should be visible");
        c.inventory().addItem(new ItemStack(Items.STONE_PICKAXE));
        c.inventory().addItem(new ItemStack(Items.STONE_AXE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:jungle_log", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished");
            h.assertTrue(c.getMainHandItem().is(Items.STONE_AXE), "main hand holds " + c.getMainHandItem());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void breakingABlockWearsTheHeldTool(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(4, 2, 2, Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(4, 2, 2))), "stone should be visible");
        c.inventory().addItem(new ItemStack(Items.STONE_PICKAXE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:stone", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(c.getMainHandItem().is(Items.STONE_PICKAXE), "main hand holds " + c.getMainHandItem());
            h.assertTrue(
                    c.getMainHandItem().getDamageValue() == 1,
                    "one point of durability per block, got "
                            + c.getMainHandItem().getDamageValue());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void theLastUseBreaksTheHeldTool(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(4, 2, 2, Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(4, 2, 2))), "stone should be visible");
        ItemStack pickaxe = new ItemStack(Items.STONE_PICKAXE);
        pickaxe.setDamageValue(pickaxe.getMaxDamage() - 1);
        c.inventory().addItem(pickaxe);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:stone", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    c.getMainHandItem().isEmpty(),
                    "the last use must break the tool, main hand holds " + c.getMainHandItem());
        });
    }

    @GameTest
    public void unknownBlockDoesNotParse(GameTestHelper h) {
        h.assertTrue(BlockMatcher.parse("nonsense:block").isEmpty(), "unknown block must not parse");
        h.assertTrue(BlockMatcher.parse("oak_log").isPresent(), "default namespace should be minecraft");
        h.assertTrue(BlockMatcher.parse("#minecraft:logs").isPresent(), "tags should parse");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void miningSearchExposesSelectedBlockCandidates(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos relative = new BlockPos(6, 2, 2);
        BlockPos target = h.absolutePos(relative);
        h.setBlock(relative, Blocks.ACACIA_LOG);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        h.assertTrue(GameTestSupport.observeVisible(h, c, target), "target log should be visible");
        MineBlocksTask task = mine("minecraft:acacia_log", 1);
        ExecutionCoordinator runner = runner(c, new Result());
        runner.start(task, "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(
                    task.debugWorkSets().stream()
                            .flatMap(set -> set.cells().stream())
                            .anyMatch(cell -> cell.x() == target.getX()
                                    && cell.y() == target.getY()
                                    && cell.z() == target.getZ()),
                    "task work set should contain the live mining candidate");
            var targets = task.debugTargets();
            h.assertTrue(
                    targets.stream()
                            .anyMatch(debug -> debug.action() == DebugAction.BREAK
                                    && debug.x() == target.getX()
                                    && debug.y() == target.getY()
                                    && debug.z() == target.getZ()),
                    "selected mine candidate missing: " + targets);
        });
    }

    private static String coords(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    // Emerald is 500 ticks bare-handed (no correct tool drops), so the budget must cover the walk plus the break.
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void mineAtBreaksTargetAndCollects(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 2, Blocks.EMERALD_BLOCK);
        h.setBlock(6, 2, 4, Blocks.EMERALD_BLOCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        // An emerald block only drops with an iron pickaxe or better, as in vanilla.
        c.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 2));
        h.assertTrue(GameTestSupport.observeVisible(h, c, target), "emerald target should be directly visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlockAtTask(target), "mine_block_at");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("mined minecraft:emerald_block at " + coords(target)
                            + " and took 1 minecraft:emerald_block"),
                    "summary was " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(6, 2, 4)).is(Blocks.EMERALD_BLOCK), "the other block must stay");
            h.assertTrue(
                    c.inventory().countItem(Items.EMERALD_BLOCK) == 1,
                    "drops collected: " + c.inventory().countItem(Items.EMERALD_BLOCK));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void mineAtChangedBlockFails(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 2, Blocks.LAPIS_BLOCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 2));
        h.assertTrue(GameTestSupport.observeVisible(h, c, target), "initial lapis block should be directly visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlockAtTask(target), "mine_block_at");
        int[] ticks = {0};
        h.succeedWhen(() -> {
            runner.tick();
            if (++ticks[0] == 5) {
                h.setBlock(6, 2, 2, Blocks.GOLD_BLOCK);
            }
            h.assertTrue(ticks[0] >= 6, "waiting for the block change");
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.startsWith("the block at ")
                            && result.summary.endsWith(" changed before you could mine it"),
                    "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void mineAtWithTheExpectedBlockMinesIt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 2, Blocks.EMERALD_BLOCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MineBlockAtTask(
                        target,
                        false,
                        32,
                        true,
                        "minecraft:emerald_block",
                        h.getLevel().dimension().identifier().toString()),
                "mine_block_at");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(6, 2, 2)).isAir(), "the expected block must be mined");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void mineAtWithAChangedExpectedBlockLeavesItAlone(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 2, Blocks.LAPIS_BLOCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        h.setBlock(6, 2, 2, Blocks.GOLD_BLOCK);
        runner.start(
                new MineBlockAtTask(
                        target,
                        false,
                        32,
                        true,
                        "minecraft:lapis_block",
                        h.getLevel().dimension().identifier().toString()),
                "mine_block_at");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail: " + result.status + " " + result.summary);
        h.assertTrue(
                result.summary.equals("the block at " + coords(target)
                        + " is now minecraft:gold_block, not minecraft:lapis_block; it changed since the order, so you"
                        + " left it alone"),
                "summary was " + result.summary);
        h.assertTrue(h.getBlockState(new BlockPos(6, 2, 2)).is(Blocks.GOLD_BLOCK), "the new block must stay");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void mineAtInAnotherDimensionFailsWithoutMining(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 2, Blocks.DIAMOND_BLOCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MineBlockAtTask(target, true, 32, true, "minecraft:diamond_block", "minecraft:the_nether"),
                "mine_block_at");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail: " + result.status + " " + result.summary);
        h.assertTrue(
                result.summary.startsWith("the block at " + coords(target) + " is in minecraft:the_nether, not here")
                        && result.summary.endsWith("; you did not mine anything"),
                "summary was " + result.summary);
        h.assertTrue(h.getBlockState(new BlockPos(6, 2, 2)).is(Blocks.DIAMOND_BLOCK), "the block must stay");
        h.succeed();
    }

    @GameTest
    public void mineAtAirFails(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlockAtTask(target), "mine_block_at");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail");
        h.assertTrue(result.summary.equals("there is no block at " + coords(target)), "summary was " + result.summary);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void mineAtUnbreakableFails(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 2, Blocks.BEDROCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 2));
        h.assertTrue(GameTestSupport.observeVisible(h, c, target), "bedrock target should be directly visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlockAtTask(target), "mine_block_at");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail");
        h.assertTrue(
                result.summary.equals("minecraft:bedrock at " + coords(target) + " can't be broken"),
                "summary was " + result.summary);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void mineAtProtectedFails(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 2, Blocks.PRISMARINE_BRICKS);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 2));
        c.hands().overrideProtection(p -> p.equals(target));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlockAtTask(target), "mine_block_at");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.contains("is protected by the server"),
                    "summary must name the server: " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(6, 2, 2)).is(Blocks.PRISMARINE_BRICKS), "block must stay");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void mineBlocksSkipsProtected(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 2, Blocks.DARK_PRISMARINE);
        h.setBlock(10, 2, 5, Blocks.DARK_PRISMARINE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(6, 2, 2))),
                "near protected block should be visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(10, 2, 5))),
                "farther block should be visible");
        BlockPos nearer = h.absolutePos(new BlockPos(6, 2, 2));
        c.hands().overrideProtection(p -> p.equals(nearer));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:dark_prismarine", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    h.getBlockState(new BlockPos(6, 2, 2)).is(Blocks.DARK_PRISMARINE), "the protected block must stay");
            h.assertTrue(h.getBlockState(new BlockPos(10, 2, 5)).is(Blocks.AIR), "the farther block must be mined");
        });
    }

    /** A block hidden inside a hill stays unknown until excavation exposes it. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void minesBlockBuriedInAHill(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 5; x <= 9; x++) {
            for (int z = 5; z <= 9; z++) {
                for (int y = 2; y <= 4; y++) {
                    h.setBlock(new BlockPos(x, y, z), Blocks.GRASS_BLOCK);
                }
            }
        }
        h.setBlock(new BlockPos(7, 3, 7), Blocks.GRANITE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:granite", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(
                    result.status == TaskStatus.FAILED,
                    "hidden granite must stay unknown: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("no minecraft:granite observed or remembered nearby; "
                            + "use search_resource to search for it, or look_around for a visible exposure"),
                    "summary was " + result.summary);
            h.assertTrue(
                    countBlocks(h, Blocks.GRANITE, new BlockPos(7, 3, 7)) == 1,
                    "the hidden granite must stay in place");
        });
    }

    /**
     * Two trunks side by side: the companion must finish the tree it started on before moving to the other one, so
     * the four logs of one tree are gone while the other tree stands untouched.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void fellsOneTreeBeforeTheNext(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int y = 2; y <= 6; y++) {
            h.setBlock(new BlockPos(7, y, 7), Blocks.OAK_LOG);
            h.setBlock(new BlockPos(10, y, 3), Blocks.OAK_LOG);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(7, 2, 7))),
                "first tree should be directly visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(10, 2, 3))),
                "second tree should be directly visible");
        // Dirt to pillar up the trunk: the upper logs are out of reach from the ground.
        c.inventory().addItem(new ItemStack(Items.DIRT, 16));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        // A radius that holds both trees and nothing else in the shared world: a wide search would let another test's
        // oak log count against the five.
        runner.start(new MineBlocksTask(BlockMatcher.parse("minecraft:oak_log").orElseThrow(), 5, 10), "mine_blocks");
        h.succeedWhen(() -> {
            for (int y = 2; y <= 6; y++) {
                if (h.getBlockState(new BlockPos(7, y, 7)).is(Blocks.OAK_LOG))
                    GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(7, y, 7)));
                if (h.getBlockState(new BlockPos(10, y, 3)).is(Blocks.OAK_LOG))
                    GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(10, y, 3)));
            }
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            int firstTree = 0;
            for (int y = 2; y <= 6; y++) {
                if (h.getBlockState(new BlockPos(7, y, 7)).is(Blocks.OAK_LOG)) {
                    firstTree++;
                }
            }
            h.assertTrue(firstTree == 0, "the first tree still has " + firstTree + " logs");
        });
    }

    /** A pointed log is the whole trunk, not one block: mine_block_at must take the column down. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void mineAtLogFellsTheWholeTrunk(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int y = 2; y <= 5; y++) {
            h.setBlock(new BlockPos(6, y, 6), Blocks.OAK_LOG);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.IRON_AXE));
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlockAtTask(target), "mine_block_at");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            for (int y = 2; y <= 5; y++) {
                h.assertTrue(h.getBlockState(new BlockPos(6, y, 6)).isAir(), "log left at y " + y);
            }
        });
    }

    /**
     * Two trunks; only the feet were observed. After the first break the next log up is outside the sight cache, and
     * the miner must follow the connected trunk instead of jumping to the other tree.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void finishesTheStartedTrunkBeforeAnotherTree(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int y = 2; y <= 5; y++) {
            h.setBlock(new BlockPos(7, y, 7), Blocks.OAK_LOG);
            h.setBlock(new BlockPos(10, y, 3), Blocks.OAK_LOG);
        }
        for (int y = 3; y <= 5; y++) {
            leaf(h, 6, y, 7);
            leaf(h, 8, y, 7);
            leaf(h, 7, y, 6);
            leaf(h, 7, y, 8);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.DIRT, 16));
        c.inventory().addItem(new ItemStack(Items.IRON_AXE));
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(7, 2, 7))), "first base visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(10, 2, 3))), "second base visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MineBlocksTask(
                        BlockMatcher.parse("minecraft:oak_log").orElseThrow(), 3, 32, c.blockPosition(), true),
                "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            for (int y = 2; y <= 4; y++) {
                h.assertTrue(h.getBlockState(new BlockPos(7, y, 7)).isAir(), "first trunk log left at y " + y);
            }
            h.assertTrue(h.getBlockState(new BlockPos(7, 5, 7)).is(Blocks.OAK_LOG), "the third log stops the count");
            for (int y = 2; y <= 5; y++) {
                h.assertTrue(
                        h.getBlockState(new BlockPos(10, y, 3)).is(Blocks.OAK_LOG),
                        "the second tree must not be touched at y " + y + "; " + result.summary);
            }
        });
    }

    /** Persistent leaves, so they do not decay while the test waits. */
    private static void leaf(GameTestHelper h, int x, int y, int z) {
        h.setBlock(new BlockPos(x, y, z), Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true));
    }

    /**
     * An unseen target is looked for once through the bound search port, then the job reports the existing message.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void missingTargetSearchesOnceBeforeFailing(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        java.util.concurrent.atomic.AtomicInteger created = new java.util.concurrent.atomic.AtomicInteger();
        MineBlocksTask task = new MineBlocksTask(
                new BlockFilter(BlockMatcher.parse("minecraft:spruce_log").orElseThrow(), List.of()),
                3,
                16,
                null,
                false,
                false,
                false,
                null,
                0,
                (companion, caller, blockOrTag, radius, maxTicks) -> {
                    created.incrementAndGet();
                    return new SearchStub();
                },
                true,
                null);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task, "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(created.get(), 1, "exactly one bounded search");
            h.assertTrue(result.summary.startsWith("no minecraft:spruce_log"), "summary was " + result.summary);
        });
    }

    /**
     * The search sees a target the job's own radius could not: the one re-scan must use the search's reach and the
     * job must then mine the block, not merely finish.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void aSearchThatSeesTheTargetLetsTheJobMineIt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos log = new BlockPos(10, 2, 2);
        h.setBlock(log, Blocks.SPRUCE_LOG);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        java.util.concurrent.atomic.AtomicInteger created = new java.util.concurrent.atomic.AtomicInteger();
        MineBlocksTask task = new MineBlocksTask(
                new BlockFilter(BlockMatcher.parse("minecraft:spruce_log").orElseThrow(), List.of()),
                1,
                4,
                null,
                true,
                false,
                false,
                null,
                0,
                (companion, caller, blockOrTag, radius, maxTicks) -> {
                    created.incrementAndGet();
                    return new SearchStub(() -> GameTestSupport.observeVisible(h, companion, h.absolutePos(log)));
                },
                true,
                null);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task, "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) {
                return;
            }
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(created.get(), 1, "exactly one bounded search");
            h.assertTrue(h.getBlockState(log).isAir(), "the block the search saw must be mined: " + result.summary);
            h.assertTrue(
                    c.inventory().countItem(Items.SPRUCE_LOG) >= 1,
                    "the mined drop must be collected: " + result.summary);
        });
    }

    /**
     * The real {@code FriendaiTools} composition hands {@code mine_blocks} a working search. The server search cannot
     * finish without an online owner here, which is exactly the actionable reason the job must report instead of the
     * generic "observed or remembered nearby" refusal a disabled port would leave.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void realCompositionSurfacesTheSearchReason(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        var mineBlocks =
                FriendaiTools.build(() -> 8, MemoryAccess.DISABLED).taskTools().get("mine_blocks");
        Task task = mineBlocks
                .factory()
                .create(
                        c,
                        JsonParser.parseString("{\"block\":\"minecraft:spruce_log\",\"count\":1}")
                                .getAsJsonObject());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task, "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) {
                return;
            }
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertFalse(
                    result.summary.startsWith("no minecraft:spruce_log observed or remembered nearby"),
                    "a wired search must replace the disabled-port refusal: " + result.summary);
            h.assertTrue(result.summary.contains("search"), "the search's own reason is reported: " + result.summary);
        });
    }

    /** explore:false keeps the old refusal byte for byte and never creates a search. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void exploreFalseNeverSearches(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        java.util.concurrent.atomic.AtomicInteger created = new java.util.concurrent.atomic.AtomicInteger();
        MineBlocksTask task = new MineBlocksTask(
                new BlockFilter(BlockMatcher.parse("minecraft:spruce_log").orElseThrow(), List.of()),
                3,
                16,
                null,
                false,
                false,
                false,
                null,
                0,
                (companion, caller, blockOrTag, radius, maxTicks) -> {
                    created.incrementAndGet();
                    return new SearchStub();
                },
                false,
                null);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task, "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(created.get(), 0, "explore:false must not search");
        });
    }

    /**
     * A call that named its own origin keeps the job around it: the one bounded search must not start from the
     * companion and wander away from the place the caller named.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void anExplicitOriginNeverSearchesAwayFromIt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        java.util.concurrent.atomic.AtomicInteger created = new java.util.concurrent.atomic.AtomicInteger();
        BlockPos origin = h.absolutePos(new BlockPos(12, 2, 12));
        MineBlocksTask task = new MineBlocksTask(
                new BlockFilter(BlockMatcher.parse("minecraft:spruce_log").orElseThrow(), List.of()),
                1,
                8,
                origin,
                false,
                false,
                false,
                null,
                0,
                (companion, caller, blockOrTag, radius, maxTicks) -> {
                    created.incrementAndGet();
                    return new SearchStub();
                },
                true,
                null);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task, "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) {
                return;
            }
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(created.get(), 0, "an explicit origin must not delegate a search");
            h.assertTrue(result.summary.startsWith("no minecraft:spruce_log"), "summary was " + result.summary);
            h.assertTrue(
                    result.summary.contains(origin.getX() + " " + origin.getY() + " " + origin.getZ()),
                    "the miss must name the origin: " + result.summary);
            h.assertTrue(
                    result.summary.contains("(go_to)"),
                    "a coordinates origin is reached with go_to, which takes a point: " + result.summary);
            h.assertFalse(
                    result.summary.contains("go_to_place"),
                    "a coordinates origin has no remembered place name for go_to_place: " + result.summary);
            h.assertFalse(
                    result.summary.contains("search_resource"),
                    "the miss must not point at a search that cannot use the origin: " + result.summary);
        });
    }

    /**
     * The tool call's caller reaches the delegated search unchanged: neither the tool nor the task may mint an
     * authority of its own.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void theDelegatedSearchKeepsTheToolsCaller(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        java.util.concurrent.atomic.AtomicReference<dev.friendai.execution.tool.Caller> seen =
                new java.util.concurrent.atomic.AtomicReference<>();
        dev.friendai.task.BlockSearchTaskFactory recording = (companion, caller, blockOrTag, radius, maxTicks) -> {
            seen.set(caller);
            return new SearchStub();
        };
        var tools = new dev.friendai.features.mining.minecraft.tool.GatheringTools(
                () -> 8,
                () -> 8,
                () -> true,
                () -> true,
                ignored -> null,
                dev.friendai.features.places.minecraft.PlaceService.unavailable(),
                recording);
        dev.friendai.execution.tool.Caller caller = new dev.friendai.execution.tool.Caller(
                java.util.UUID.randomUUID(), "trusted", dev.friendai.execution.tool.AccessLevel.TRUSTED);
        Task task = mineBlocksDefinition(tools)
                .callerFactory()
                .create(
                        c,
                        caller,
                        JsonParser.parseString("{\"block\":\"minecraft:spruce_log\",\"count\":1}")
                                .getAsJsonObject());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task, "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) {
                return;
            }
            h.assertTrue(seen.get() != null, "the delegated search must run: " + result.summary);
            h.assertTrue(
                    seen.get() == caller,
                    "the search must keep the tool call's caller, not a minted one: " + seen.get());
        });
    }

    /** The one bounded search the mining job ticks for itself; one tick is enough for the re-scan to run. */
    private static final class SearchStub implements Task {
        private final Runnable onTick;
        private final TaskStatus status;
        private final String summary;

        SearchStub() {
            this(null, TaskStatus.SUCCESS, "");
        }

        SearchStub(Runnable onTick) {
            this(onTick, TaskStatus.SUCCESS, "");
        }

        SearchStub(TaskStatus status, String summary) {
            this(null, status, summary);
        }

        private SearchStub(Runnable onTick, TaskStatus status, String summary) {
            this.onTick = onTick;
            this.status = status;
            this.summary = summary;
        }

        @Override
        public String type() {
            return "search_resource";
        }

        @Override
        public void start(TaskContext c) {}

        @Override
        public TaskStatus tick(TaskContext c) {
            if (onTick != null) {
                onTick.run();
            }
            return status;
        }

        @Override
        public void stop(TaskContext c) {}

        @Override
        public String describe() {
            return "searching for the block";
        }

        @Override
        public String resultSummary() {
            return summary;
        }
    }

    /**
     * The tool definition {@code GatheringTools} registers, so a GameTest can drive its real caller-aware factory.
     */
    private static dev.friendai.server.execution.tools.TaskToolDefinition mineBlocksDefinition(
            dev.friendai.features.mining.minecraft.tool.GatheringTools tools) {
        dev.friendai.execution.tool.ToolRegistry<CompanionEntity> registry =
                new dev.friendai.execution.tool.ToolRegistry<>();
        var contributions = new dev.friendai.server.execution.tools.FeatureToolRegistry(
                registry, definition -> new dev.friendai.execution.tool.Tool<CompanionEntity>() {
                    @Override
                    public String name() {
                        return definition.name();
                    }

                    @Override
                    public String description() {
                        return definition.description();
                    }

                    @Override
                    public com.google.gson.JsonObject schema() {
                        return definition.schema();
                    }

                    @Override
                    public dev.friendai.execution.tool.AccessLevel minAccess() {
                        return definition.minAccess();
                    }

                    @Override
                    public dev.friendai.execution.tool.ToolResult execute(
                            CompanionEntity companion, com.google.gson.JsonObject args) {
                        return dev.friendai.execution.tool.ToolResult.ok(definition.name());
                    }
                });
        tools.register(contributions);
        return contributions.taskDefinitions().get("mine_blocks");
    }

    /** A failed search after some blocks were mined keeps both the count and the search's reason. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1400)
    public void aFailedSearchKeepsWhatWasAlreadyMined(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos log = new BlockPos(5, 2, 2);
        h.setBlock(log, Blocks.SPRUCE_LOG);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(log)), "the log must be visible");
        java.util.concurrent.atomic.AtomicInteger created = new java.util.concurrent.atomic.AtomicInteger();
        MineBlocksTask task = new MineBlocksTask(
                new BlockFilter(BlockMatcher.parse("minecraft:spruce_log").orElseThrow(), List.of()),
                2,
                8,
                null,
                true,
                false,
                false,
                null,
                0,
                (companion, caller, blockOrTag, radius, maxTicks) -> {
                    created.incrementAndGet();
                    return new SearchStub(TaskStatus.FAILED, "search reached its configured tick budget");
                },
                true,
                null);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task, "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) {
                return;
            }
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(created.get(), 1, "the one search ran");
            h.assertTrue(
                    result.summary.contains("mined 1 of 2"),
                    "the achieved count must survive a failed search: " + result.summary);
            h.assertTrue(
                    result.summary.contains("search reached its configured tick budget"),
                    "the search's reason must be reported: " + result.summary);
        });
    }

    /** A log with every face but the floor covered: no standing spot can see it. */
    private static void buryLog(GameTestHelper h) {
        h.setBlock(new BlockPos(6, 2, 2), Blocks.OAK_LOG);
        leaf(h, 6, 3, 2);
        leaf(h, 5, 2, 2);
        leaf(h, 7, 2, 2);
        leaf(h, 6, 2, 1);
        leaf(h, 6, 2, 3);
    }

    /** A hidden log is not discoverable through leaves without a separate task first exposing it. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void digsLeavesToTheHiddenLog(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        buryLog(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:oak_log", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(
                    result.status == TaskStatus.FAILED,
                    "hidden log must stay unknown: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals("no minecraft:oak_log observed or remembered nearby; "
                            + "use search_resource to search for it, or look_around for a visible exposure"),
                    "summary was " + result.summary);
            h.assertTrue(
                    countBlocks(h, Blocks.OAK_LOG, new BlockPos(6, 2, 2)) == 1, "the hidden log must stay in place");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void mineAtHiddenLogFails(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        buryLog(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlockAtTask(target), "mine_block_at");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary.equals(coords(target) + " is hidden behind another block"),
                    "summary was " + result.summary);
            h.assertTrue(countBlocks(h, Blocks.OAK_LOG, new BlockPos(6, 2, 2)) == 1, "the hidden log must stay");
        });
    }

    /** Leaves cover one side only: the companion must step around them instead of mining through them. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void minesAroundLeavesInTheWay(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(new BlockPos(6, 2, 2), Blocks.OAK_LOG);
        leaf(h, 5, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 8);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(6, 2, 2))),
                "log should be visible around the leaf");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:oak_log", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(countBlocks(h, Blocks.OAK_LOG, new BlockPos(6, 2, 2)) == 0, "the log must be mined");
            h.assertTrue(h.getBlockState(new BlockPos(5, 2, 2)).is(Blocks.OAK_LEAVES), "the leaves must stay");
        });
    }

    /** A breaker allowed to dig must break the leaf that hides the log it was sent for. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void breakerDigsCoverToReachALog(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        buryLog(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 2));
        var breaker = new BlockBreaker(
                List.of(target), state -> state.is(Blocks.OAK_LOG), true, false, true, false, null, SoftCover::isCover);
        TaskContext context = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            breaker.tick(context);
            h.assertTrue(h.getBlockState(new BlockPos(6, 2, 2)).isAir(), "the covered log must be cut");
            int left = 0;
            for (BlockPos leaf : List.of(
                    new BlockPos(6, 3, 2),
                    new BlockPos(5, 2, 2),
                    new BlockPos(7, 2, 2),
                    new BlockPos(6, 2, 1),
                    new BlockPos(6, 2, 3))) {
                if (h.getBlockState(leaf).is(Blocks.OAK_LEAVES)) {
                    left++;
                }
            }
            h.assertTrue(left < 5, "the cover hiding the log must be broken");
        });
    }

    /**
     * A mined block drops its item the way a player's does: it lands on the ground and lies there for the vanilla
     * pickup delay before the companion takes it, instead of vanishing into the inventory on the break tick.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void minedDropFallsBeforeItIsCollected(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos log = new BlockPos(6, 2, 2);
        h.setBlock(log, Blocks.ACACIA_LOG);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(log)), "log should be directly visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:acacia_log", 1), "mine_blocks");
        int[] ticks = {0};
        int[] brokenAt = {-1};
        boolean[] sawItem = {false};
        h.succeedWhen(() -> {
            ticks[0]++;
            runner.tick();
            if (h.getLevel().getBlockState(h.absolutePos(log)).isAir()) {
                if (brokenAt[0] < 0) {
                    brokenAt[0] = ticks[0];
                }
                if (!h.getLevel()
                        .getEntitiesOfClass(ItemEntity.class, new AABB(h.absolutePos(log)).inflate(2.0))
                        .isEmpty()) {
                    sawItem[0] = true;
                }
                if (ticks[0] - brokenAt[0] < 8) {
                    h.assertValueEqual(
                            c.inventory().countItem(Items.ACACIA_LOG), 0, "the drop was taken on the break tick");
                }
            }
            if (result.status != null) {
                h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + " " + result.summary);
                h.assertValueEqual(c.inventory().countItem(Items.ACACIA_LOG), 1, "the mined log must be collected");
                h.assertTrue(sawItem[0], "no item entity was seen on the ground");
            }
        });
    }

    /**
     * A drop the companion can never reach must not hold up the job: the mined log still counts and the task still
     * finishes, leaving the sealed drop where it lies.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void pickupDoesNotStallMining(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos log = new BlockPos(6, 2, 2);
        h.setBlock(log, Blocks.ACACIA_LOG);
        sealDrop(h, 10, 3, 2);
        dropItem(h, 10.5, 3.0, 2.5, new ItemStack(Items.COBBLESTONE, 3));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(log)), "log should be directly visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:acacia_log", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.ACACIA_LOG), 1, "the mined log must be collected");
            h.assertValueEqual(sealedItems(h), 3, "the sealed drop must stay on the ground");
        });
    }

    /** A stone box around one cell, so a drop inside it can be seen by the search but never reached. */
    private static void sealDrop(GameTestHelper h, int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    h.setBlock(
                            new BlockPos(x + dx, y + dy, z + dz),
                            dx == 0 && dy == 0 && dz == 0 ? Blocks.AIR : Blocks.STONE);
                }
            }
        }
    }

    private static int sealedItems(GameTestHelper h) {
        return h
                .getLevel()
                .getEntitiesOfClass(ItemEntity.class, new AABB(h.absolutePos(new BlockPos(10, 3, 2))))
                .stream()
                .filter(e -> e.getItem().is(Items.COBBLESTONE))
                .mapToInt(e -> e.getItem().getCount())
                .sum();
    }

    private static ItemEntity dropItem(GameTestHelper h, double x, double y, double z, ItemStack stack) {
        Vec3 p = h.absoluteVec(new Vec3(x, y, z));
        ItemEntity e = new ItemEntity(h.getLevel(), p.x, p.y, p.z, stack);
        e.setDeltaMovement(Vec3.ZERO);
        h.getLevel().addFreshEntity(e);
        return e;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void mineLogsStopsBeforeDroppingWhenFull(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos log = new BlockPos(6, 2, 2);
        h.setBlock(log, Blocks.ACACIA_LOG);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(log)), "log should be directly visible");
        for (int i = 0; i < 27; i++) {
            c.inventory().addItem(new ItemStack(Items.DIRT, 64));
        }
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(mine("minecraft:acacia_log", 1), "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status != null, "still running");
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status + " " + result.summary);
            h.assertTrue(h.getBlockState(log).is(Blocks.ACACIA_LOG), "the log must not be broken without room");
            h.assertTrue(result.summary.contains("inventory full"), result.summary);
        });
    }

    /** The reported bug: the drop fell into the one-block pit the mine left, and the old eye reach never took it. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void mineAtTakesTheDropFromTheHoleItDug(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        // A stone floor under the pit, so the drop rests one block below the walking surface.
        for (int x = 5; x <= 7; x++) {
            for (int z = 1; z <= 3; z++) {
                h.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
            }
        }
        h.setBlock(new BlockPos(6, 1, 2), Blocks.COAL_ORE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(Items.WOODEN_PICKAXE.getDefaultInstance());
        BlockPos target = h.absolutePos(new BlockPos(6, 1, 2));
        h.assertTrue(GameTestSupport.observeVisible(h, c, target), "the ore should be visible from the rim");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlockAtTask(target), "mine_block_at");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(c.inventory().countItem(Items.COAL) == 1, "coal taken from the hole: " + result.summary);
            h.assertTrue(
                    h.getLevel()
                            .getEntitiesOfClass(ItemEntity.class, new AABB(target).inflate(6))
                            .isEmpty(),
                    "nothing left on the ground: " + result.summary);
            h.assertTrue(result.summary.contains("and took 1 minecraft:coal"), result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void mineAtRefusesAFullInventory(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos ore = new BlockPos(6, 2, 2);
        h.setBlock(ore, Blocks.COAL_ORE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(Items.WOODEN_PICKAXE.getDefaultInstance());
        for (int i = 0; i < 27; i++) {
            c.inventory().addItem(new ItemStack(Items.DIRT, 64));
        }
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(ore)), "ore should be visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlockAtTask(h.absolutePos(ore)), "mine_block_at");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("inventory is full"), result.summary);
            h.assertTrue(h.getBlockState(ore).is(Blocks.COAL_ORE), "the ore must stay: " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void mineAtMinesTheWholeVein(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos[] vein = {new BlockPos(6, 2, 2), new BlockPos(6, 3, 2), new BlockPos(6, 2, 3)};
        for (BlockPos cell : vein) {
            h.setBlock(cell, Blocks.COAL_ORE);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        for (BlockPos cell : vein) {
            h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(cell)), "ore should be visible: " + cell);
        }
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlockAtTask(h.absolutePos(vein[0])), "mine_block_at");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            for (BlockPos cell : vein) {
                h.assertTrue(h.getBlockState(cell).is(Blocks.AIR), "vein cell left at " + cell + ": " + result.summary);
            }
            h.assertTrue(c.inventory().countItem(Items.COAL) == 3, "coal taken: " + result.summary);
            h.assertTrue(
                    h.getLevel()
                            .getEntitiesOfClass(ItemEntity.class, new AABB(h.absolutePos(vein[0])).inflate(8))
                            .isEmpty(),
                    "nothing left on the ground: " + result.summary);
            h.assertTrue(result.summary.startsWith("mined 3 minecraft:coal_ore at "), result.summary);
            h.assertTrue(result.summary.contains("took 3 minecraft:coal"), result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void mineAtStopsAtAProtectedVeinNeighbour(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos first = new BlockPos(6, 2, 2);
        BlockPos guarded = new BlockPos(6, 2, 3);
        h.setBlock(first, Blocks.COAL_ORE);
        h.setBlock(guarded, Blocks.COAL_ORE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        BlockPos protectedCell = h.absolutePos(guarded);
        c.hands().overrideProtection(pos -> pos.equals(protectedCell));
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(first)), "first ore should be visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new MineBlockAtTask(h.absolutePos(first)), "mine_block_at");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(h.getBlockState(first).is(Blocks.AIR), "the pointed block should be mined: " + result.summary);
            h.assertTrue(h.getBlockState(guarded).is(Blocks.COAL_ORE), "a protected neighbour must stay");
            h.assertTrue(result.summary.contains("stopped at a neighbour"), result.summary);
            h.assertTrue(result.summary.contains("protected"), result.summary);
        });
    }

    /**
     * A drop the sweep cannot reach is reported with its cell instead of a claim of success, and a later
     * {@code pickup_items} round takes it.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void mineAtReportsALeftDropThenPickupTakesIt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos ore = new BlockPos(10, 2, 2);
        h.setBlock(ore, Blocks.COAL_ORE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(Items.IRON_PICKAXE.getDefaultInstance());
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(ore)), "ore should be visible");
        Result mined = new Result();
        ExecutionCoordinator runner = runner(c, mined);
        runner.start(new MineBlockAtTask(h.absolutePos(ore)), "mine_block_at");
        BlockPos parked = h.absolutePos(new BlockPos(13, 2, 5));
        boolean[] ready = {false};
        Result picked = new Result();
        ExecutionCoordinator pickupRunner = runner(c, picked);
        boolean[] pickupStarted = {false};
        h.succeedWhen(() -> {
            runner.tick();
            if (!ready[0] && h.getBlockState(ore).isAir()) {
                // The drop ends up away from the companion (a fall off a ledge) while a hostile pauses the sweep.
                for (ItemEntity item :
                        h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(h.absolutePos(ore)).inflate(3))) {
                    item.setPos(parked.getX() + 0.5, parked.getY(), parked.getZ() + 0.5);
                    item.setDeltaMovement(Vec3.ZERO);
                    Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 3, 2, 2);
                    zombie.setNoAi(true);
                    ready[0] = true;
                    break;
                }
            }
            h.assertTrue(ready[0], "waiting for the drop to fall: " + mined.summary);
            h.assertTrue(mined.status == TaskStatus.SUCCESS, "not finished: " + mined.status + " " + mined.summary);
            h.assertTrue(mined.summary.contains("is still at"), mined.summary);
            h.assertTrue(mined.summary.contains("pickup_items"), mined.summary);
            h.assertTrue(
                    mined.summary.contains(parked.getX() + " " + parked.getY() + " " + parked.getZ()), mined.summary);
            if (!pickupStarted[0]) {
                h.getLevel()
                        .getEntitiesOfClass(Zombie.class, c.getBoundingBox().inflate(16))
                        .forEach(zombie -> zombie.kill(h.getLevel()));
                pickupRunner.start(new PickupItemsTask(16), "pickup_items");
                pickupStarted[0] = true;
            }
            pickupRunner.tick();
            h.assertTrue(picked.status != null, "waiting for pickup_items: " + picked.summary);
            h.assertTrue(picked.status == TaskStatus.SUCCESS, "pickup: " + picked.status + " " + picked.summary);
            h.assertTrue(c.inventory().countItem(Items.COAL) == 1, "coal taken by pickup_items: " + picked.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void originSkipsAProtectedNearestCandidate(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos origin = new BlockPos(4, 2, 2);
        BlockPos stone = new BlockPos(2, 2, 6);
        h.setBlock(origin, Blocks.BEDROCK);
        h.setBlock(stone, Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.DIAMOND_PICKAXE));
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(origin)), "bedrock should be visible");
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(stone)), "stone should be visible");
        TaskContext context = new TaskContext(c, h.getLevel());
        h.assertFalse(
                context.resources()
                        .knownOrVisible(c, BlockMatcher.parse("minecraft:stone").orElseThrow(), 16, 8)
                        .isEmpty(),
                "stone should be in the evidence");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MineBlocksTask(
                        new BlockFilter(BlockMatcher.parse("minecraft:stone").orElseThrow(), List.of()),
                        1,
                        8,
                        h.absolutePos(origin),
                        true,
                        false,
                        false,
                        null,
                        0),
                "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) {
                return;
            }
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(countBlocks(h, Blocks.STONE, stone) == 0, "legal stone was not mined: " + result.summary);
            h.assertTrue(countBlocks(h, Blocks.BEDROCK, origin) == 1, "bedrock must stay");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void untilItemStopsAfterTheTakenCount(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos[] stones = {new BlockPos(4, 2, 2), new BlockPos(4, 2, 4)};
        for (BlockPos stone : stones) {
            h.setBlock(stone, Blocks.STONE);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.DIAMOND_PICKAXE));
        for (BlockPos stone : stones) {
            h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(stone)), "stone should be visible");
        }
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MineBlocksTask(
                        new BlockFilter(BlockMatcher.parse("minecraft:stone").orElseThrow(), List.of()),
                        2,
                        16,
                        null,
                        true,
                        false,
                        false,
                        ItemMatcher.parse("minecraft:cobblestone").orElseThrow(),
                        1),
                "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) {
                return;
            }
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("took 1"), "summary was " + result.summary);
            h.assertTrue(c.inventory().countItem(Items.COBBLESTONE) >= 1, "cobblestone taken");
            h.assertTrue(countBlocks(h, Blocks.STONE, stones) > 0, "some stone should remain");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void requireToolLeavesTheBlockIntact(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos stone = new BlockPos(4, 2, 2);
        h.setBlock(stone, Blocks.STONE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(stone)), "stone should be visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new MineBlocksTask(
                        new BlockFilter(BlockMatcher.parse("minecraft:stone").orElseThrow(), List.of()),
                        1,
                        8,
                        null,
                        true,
                        false,
                        true,
                        null,
                        0),
                "mine_blocks");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) {
                return;
            }
            h.assertTrue(result.status == TaskStatus.FAILED, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(countBlocks(h, Blocks.STONE, stone) == 1, "stone must stay without a tool");
            h.assertTrue(result.summary.contains("suitable tool"), "summary was " + result.summary);
        });
    }
}
