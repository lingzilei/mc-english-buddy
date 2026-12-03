package dev.friendai.test;

import dev.friendai.debug.DebugAction;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.acquisition.ObtainStep;
import dev.friendai.features.acquisition.minecraft.ObtainSubtaskFactory;
import dev.friendai.features.farming.CellKind;
import dev.friendai.features.farming.FarmReport;
import dev.friendai.features.farming.FarmSnapshot;
import dev.friendai.features.farming.FieldCell;
import dev.friendai.features.farming.Soil;
import dev.friendai.features.farming.minecraft.FarmPass;
import dev.friendai.features.farming.minecraft.FarmSnapshotBuilder;
import dev.friendai.features.farming.minecraft.task.BonemealTask;
import dev.friendai.features.farming.minecraft.task.FarmTask;
import dev.friendai.features.farming.minecraft.task.TendFarmTask;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.server.execution.persistence.TaskRestoreRegistry;
import dev.friendai.server.execution.tools.MinecraftObtainSubtaskFactory;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AttachedStemBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;

public class FarmingTests {
    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary;
        int cancelled;
        final List<String> notices = new ArrayList<>();

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            cancelled++;
        }

        @Override
        public void onNotice(String text) {
            notices.add(text);
        }
    }

    private static ExecutionCoordinator runner(CompanionEntity c, Result result) {
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> false);
        runner.setEventSink(result);
        return runner;
    }

    /** A 3x3 plot of farmland with water in the middle; returns the eight ring cells. */
    private static BlockPos[] plot(GameTestHelper h) {
        BlockPos[] ring = new BlockPos[8];
        int i = 0;
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                if (x == 5 && z == 5) {
                    h.setBlock(x, 1, z, Blocks.WATER);
                } else {
                    h.setBlock(x, 1, z, Blocks.FARMLAND);
                    ring[i++] = new BlockPos(x, 1, z);
                }
            }
        }
        return ring;
    }

    private static FarmPass pass(GameTestHelper h, int x, int y, int z, boolean till) {
        return new FarmPass(h.absolutePos(new BlockPos(x, y, z)), 8, null, till);
    }

    private static int age(GameTestHelper h, int x, int y, int z) {
        BlockState state = h.getBlockState(new BlockPos(x, y, z));
        return state.hasProperty(net.minecraft.world.level.block.CropBlock.AGE)
                ? state.getValue(net.minecraft.world.level.block.CropBlock.AGE)
                : -1;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void harvestsMatureAndReplants(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos[] ring = plot(h);
        int[] mature = {0, 1, 2, 3};
        int[] immature = {4, 5, 6, 7};
        for (int index : mature) {
            h.setBlock(
                    ring[index].getX(),
                    2,
                    ring[index].getZ(),
                    Blocks.WHEAT.defaultBlockState().setValue(net.minecraft.world.level.block.CropBlock.AGE, 7));
        }
        for (int index : immature) {
            h.setBlock(
                    ring[index].getX(),
                    2,
                    ring[index].getZ(),
                    Blocks.WHEAT.defaultBlockState().setValue(net.minecraft.world.level.block.CropBlock.AGE, 3));
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 5);
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 4));
        FarmPass pass = pass(h, 5, 2, 5, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            FarmReport report = pass.report();
            h.assertValueEqual(report.harvested().get("minecraft:wheat"), 4, "harvested wheat " + report.harvested());
            h.assertValueEqual(report.replanted(), 4, "replanted");
            for (int index : mature) {
                int replantedAge = age(h, ring[index].getX(), 2, ring[index].getZ());
                h.assertTrue(replantedAge >= 0 && replantedAge < 7, "mature plot replanted: age " + replantedAge);
            }
            for (int index : immature) {
                int age = age(h, ring[index].getX(), 2, ring[index].getZ());
                h.assertTrue(age >= 3, "immature plot untouched, age " + age);
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void farmDebugTargetTracksSelectedCropStep(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos crop = h.absolutePos(new BlockPos(5, 2, 5));
        h.setBlock(new BlockPos(5, 1, 5), Blocks.FARMLAND);
        h.setBlock(
                new BlockPos(5, 2, 5),
                Blocks.WHEAT.defaultBlockState().setValue(net.minecraft.world.level.block.CropBlock.AGE, 7));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 5);
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 1));
        FarmTask task = new FarmTask(crop, 1, null, false);
        TaskContext context = new TaskContext(c, h.getLevel());
        task.start(context);
        task.tick(context);
        h.assertTrue(
                task.debugTargets().stream()
                        .anyMatch(target -> target.action() == DebugAction.HARVEST
                                && target.x() == crop.getX()
                                && target.y() == crop.getY()
                                && target.z() == crop.getZ()),
                "the selected mature crop should be shown as the active harvest target");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void replantsFromDrops(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos[] ring = plot(h);
        for (int index = 0; index < 4; index++) {
            h.setBlock(
                    ring[index].getX(),
                    2,
                    ring[index].getZ(),
                    Blocks.WHEAT.defaultBlockState().setValue(net.minecraft.world.level.block.CropBlock.AGE, 7));
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 5);
        FarmPass pass = pass(h, 5, 2, 5, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            h.assertValueEqual(pass.report().replanted(), 4, "replanted from the harvest drops");
            for (int index = 0; index < 4; index++) {
                int replantedAge = age(h, ring[index].getX(), 2, ring[index].getZ());
                h.assertTrue(replantedAge >= 0 && replantedAge < 7, "plot replanted: age " + replantedAge);
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void farmlandGoneSkipsReplant(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos[] ring = plot(h);
        for (int index = 0; index < 4; index++) {
            h.setBlock(
                    ring[index].getX(),
                    2,
                    ring[index].getZ(),
                    Blocks.WHEAT.defaultBlockState().setValue(net.minecraft.world.level.block.CropBlock.AGE, 7));
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        FarmPass pass = pass(h, 5, 2, 5, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        pass.tick(ctx);
        BlockPos gone = ring[3];
        h.setBlock(gone.getX(), 1, gone.getZ(), Blocks.DIRT);
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            h.assertValueEqual(pass.report().replanted(), 3, "one plot lost its farmland");
            h.assertTrue(
                    h.getBlockState(new BlockPos(gone.getX(), 1, gone.getZ())).is(Blocks.DIRT), "dirt stays");
            h.assertTrue(
                    h.getBlockState(new BlockPos(gone.getX(), 2, gone.getZ())).isAir(), "nothing planted on dirt");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void harvestsMelonKeepsStem(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(4, 1, 4, Blocks.FARMLAND);
        h.setBlock(5, 1, 4, Blocks.FARMLAND);
        h.setBlock(
                4,
                2,
                4,
                Blocks.ATTACHED_MELON_STEM.defaultBlockState().setValue(AttachedStemBlock.FACING, Direction.EAST));
        h.setBlock(5, 2, 4, Blocks.MELON);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        FarmPass pass = pass(h, 5, 2, 4, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            h.assertTrue(h.getBlockState(new BlockPos(5, 2, 4)).isAir(), "melon harvested");
            h.assertTrue(
                    h.getBlockState(new BlockPos(4, 2, 4)).is(Blocks.MELON_STEM)
                            || h.getBlockState(new BlockPos(4, 2, 4)).is(Blocks.ATTACHED_MELON_STEM),
                    "stem remains");
            h.assertTrue(c.inventory().countItem(Items.MELON_SLICE) > 0, "melon slices collected");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void harvestsSugarCaneAboveBottom(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(4, 0, 4, Blocks.STONE);
        h.setBlock(4, 1, 4, Blocks.SAND);
        h.setBlock(5, 1, 4, Blocks.WATER);
        for (int y = 2; y <= 4; y++) {
            h.setBlock(4, y, 4, Blocks.SUGAR_CANE);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        FarmPass pass = pass(h, 4, 2, 4, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            h.assertTrue(h.getBlockState(new BlockPos(4, 2, 4)).is(Blocks.SUGAR_CANE), "bottom cane remains");
            h.assertTrue(h.getBlockState(new BlockPos(4, 3, 4)).isAir(), "middle cane harvested");
            h.assertTrue(h.getBlockState(new BlockPos(4, 4, 4)).isAir(), "top cane harvested");
            h.assertValueEqual(c.inventory().countItem(Items.SUGAR_CANE), 2, "sugar cane collected");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void harvestsSweetBerries(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(4, 1, 4, Blocks.DIRT);
        h.setBlock(
                4,
                2,
                4,
                Blocks.SWEET_BERRY_BUSH
                        .defaultBlockState()
                        .setValue(net.minecraft.world.level.block.SweetBerryBushBlock.AGE, 3));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        FarmPass pass = pass(h, 4, 2, 4, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            int berries = c.inventory().countItem(Items.SWEET_BERRIES);
            h.assertTrue(
                    berries > 0,
                    "the berries the bush dropped must be collected: "
                            + pass.report().harvested());
            h.assertValueEqual(
                    pass.report().harvested().get("minecraft:sweet_berries"),
                    berries,
                    "the report counts the berries the companion took "
                            + pass.report().harvested());
            h.assertTrue(
                    h.getBlockState(new BlockPos(4, 2, 4))
                                    .getValue(net.minecraft.world.level.block.SweetBerryBushBlock.AGE)
                            < 3,
                    "the bush was picked");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800, environment = "friendai-gametest:farming_plant_crop")
    public void plantsGivenCrop(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(3, 1, 4, Blocks.WATER);
        for (int x = 4; x <= 5; x++) {
            for (int z = 4; z <= 5; z++) {
                h.setBlock(x, 1, z, Blocks.FARMLAND);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.CARROT, 4));
        FarmPass pass = new FarmPass(h.absolutePos(new BlockPos(5, 2, 5)), 8, Items.CARROT, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            h.assertValueEqual(pass.report().planted(), 4, "planted");
            for (int x = 4; x <= 5; x++) {
                for (int z = 4; z <= 5; z++) {
                    // The crop may have grown while the pass walked: any age means a planted carrot.
                    h.assertTrue(age(h, x, 2, z) >= 0, "carrot crop planted at " + x + " " + z);
                }
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void tillsNextToWater(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                h.setBlock(x, 1, z, x == 5 && z == 5 ? Blocks.WATER : Blocks.GRASS_BLOCK);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.WOODEN_HOE));
        c.inventory().addItem(new ItemStack(Items.BEETROOT_SEEDS, 8));
        FarmPass pass = new FarmPass(h.absolutePos(new BlockPos(5, 2, 5)), 8, null, true);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            h.assertTrue(pass.report().tilled() > 0, "tilled " + pass.report().tilled());
            boolean anyBeetroot = false;
            boolean anyFarmland = false;
            for (int x = 4; x <= 6; x++) {
                for (int z = 4; z <= 6; z++) {
                    anyFarmland |= h.getBlockState(new BlockPos(x, 1, z)).is(Blocks.FARMLAND);
                    anyBeetroot |= h.getBlockState(new BlockPos(x, 2, z)).is(Blocks.BEETROOTS);
                }
            }
            h.assertTrue(anyFarmland, "grass turned into farmland");
            h.assertTrue(anyBeetroot, "beetroots planted on the tilled soil");
        });
    }

    /**
     * "Plant wheat" with a hoe and seeds on grass beside water: the model named the crop and left till out, and the
     * pass found "nothing to do". Naming a crop now tills unless till is explicitly false.
     */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void namingACropTillsGrassNextToWater(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                h.setBlock(x, 1, z, x == 5 && z == 5 ? Blocks.WATER : Blocks.GRASS_BLOCK);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.WOODEN_HOE));
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 8));
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        BlockPos centre = h.absolutePos(new BlockPos(5, 2, 5));
        String at = "\"x\":" + centre.getX() + ",\"y\":" + centre.getY() + ",\"z\":" + centre.getZ();
        String sow = "{" + at + ",\"crop\":\"minecraft:wheat_seeds\"}";
        String noTill = "{" + at + ",\"crop\":\"minecraft:wheat_seeds\",\"till\":false}";
        var planned = tools.execute(new dev.friendai.agent.llm.model.ToolCall(
                "farm-test",
                "plan_farm",
                com.google.gson.JsonParser.parseString(sow).getAsJsonObject(),
                sow,
                null));
        h.assertTrue(
                !planned.error() && planned.content().contains("till"),
                "naming a crop plans tilling: " + planned.content());
        var refused = tools.execute(new dev.friendai.agent.llm.model.ToolCall(
                "farm-test",
                "plan_farm",
                com.google.gson.JsonParser.parseString(noTill).getAsJsonObject(),
                noTill,
                null));
        h.assertTrue(
                refused.content().startsWith("nothing to do"),
                "an explicit till=false still leaves the grass alone: " + refused.content());
        h.succeed();
    }

    /**
     * "Plant wheat" farmed a radius of three around the companion, found nothing and asked the owner whether to walk to
     * the pond six blocks off. A pass around the companion itself now moves there once and plants.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void aPassAroundTheCompanionMovesToTheNearestSoil(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                h.setBlock(x, 1, z, x == 5 && z == 5 ? Blocks.WATER : Blocks.GRASS_BLOCK);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 12, 2, 12);
        c.inventory().addItem(new ItemStack(Items.WOODEN_HOE));
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 8));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new FarmTask(h.absolutePos(new BlockPos(12, 2, 12)), 3, Items.WHEAT_SEEDS, true).movingToNearestWork(),
                "farm");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            boolean planted = false;
            for (int x = 4; x <= 6; x++) {
                for (int z = 4; z <= 6; z++)
                    planted |= h.getBlockState(new BlockPos(x, 2, z)).is(Blocks.WHEAT);
            }
            h.assertTrue(planted, "wheat planted by the pond: " + result.summary);
        });
    }

    /**
     * "Harvest the wheat" with the plot on the rim of the pass's circle took two ears of eight and said nothing ripe
     * was left. A pass around the companion now follows the field and takes the rest past its edge.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void aPassAroundTheCompanionTakesTheWholeFieldPastItsEdge(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        wheatPlot(h, 4, 4, 7, 7, 7);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new FarmTask(h.absolutePos(new BlockPos(2, 2, 2)), 3, null, false).movingToNearestWork(), "farm");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            int ripe = 0;
            for (int x = 4; x <= 7; x++) {
                for (int z = 4; z <= 7; z++) {
                    if (age(h, x, 2, z) == 7) ripe++;
                }
            }
            h.assertValueEqual(ripe, 0, "ripe wheat left on the field: " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void tillWithoutHoe(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                h.setBlock(x, 1, z, x == 5 && z == 5 ? Blocks.WATER : Blocks.GRASS_BLOCK);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        FarmPass pass = new FarmPass(h.absolutePos(new BlockPos(5, 2, 5)), 8, null, true);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            h.assertTrue(
                    pass.report().text(8).endsWith("; no hoe to till with"),
                    "text was " + pass.report().text(8));
        });
    }

    @GameTest
    public void reportText(GameTestHelper h) {
        Map<String, Integer> harvested = new LinkedHashMap<>();
        harvested.put("minecraft:wheat", 24);
        harvested.put("minecraft:melon_slice", 3);
        FarmReport report = new FarmReport(harvested, 20, 8, 8, 0, false);
        h.assertValueEqual(
                report.text(8),
                "harvested 24 minecraft:wheat, 3 minecraft:melon_slice; replanted 20; planted 8 new; tilled 8",
                "report text");
        h.assertValueEqual(
                new FarmReport(Map.of(), 0, 0, 0, 0, false).text(8),
                "nothing to harvest or plant within 8 blocks",
                "empty report text");
        h.succeed();
    }

    private static void wheatPlot(GameTestHelper h, int x1, int z1, int x2, int z2, int age) {
        for (int x = x1; x <= x2; x++) {
            for (int z = z1; z <= z2; z++) {
                h.setBlock(x, 1, z, Blocks.FARMLAND);
                h.setBlock(x, 2, z, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, age));
            }
        }
    }

    /**
     * An acquisition order for two carrots on a mixed plot picked carrots only: the wheat beside them stays ripe, the
     * empty soil is not sown, and the third carrot is left for whoever asks for it.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void aHarvestOrderPicksOnlyTheRequestedCropAndCount(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 10; x++) {
            h.setBlock(x, 1, 4, Blocks.FARMLAND);
        }
        for (int x = 4; x <= 6; x++) {
            h.setBlock(x, 2, 4, Blocks.CARROTS.defaultBlockState().setValue(CropBlock.AGE, 7));
        }
        for (int x = 7; x <= 9; x++) {
            h.setBlock(x, 2, 4, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 4));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        Task harvest = new MinecraftObtainSubtaskFactory()
                .create(
                        new TaskContext(c, h.getLevel()),
                        new ObtainStep.Harvest(2, "minecraft:carrots"),
                        new ObtainSubtaskFactory.Options("local", null, null, 64, 128, 800))
                .task();
        runner.start(harvest, "farm");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            int carrotsLeft = 0;
            for (int x = 4; x <= 6; x++) {
                if (age(h, x, 2, 4) == 7) carrotsLeft++;
            }
            h.assertValueEqual(carrotsLeft, 1, "carrots left for the next order: " + result.summary);
            for (int x = 7; x <= 9; x++) {
                h.assertValueEqual(age(h, x, 2, 4), 7, "wheat untouched at x=" + x + ": " + result.summary);
            }
            h.assertTrue(h.getBlockState(new BlockPos(10, 2, 4)).isAir(), "the empty soil was not sown");
            h.assertTrue(
                    result.summary.contains("minecraft:carrot"), "the report names the picked crop: " + result.summary);
            h.assertFalse(
                    result.summary.contains("minecraft:wheat"), "the report does not claim wheat: " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void farmTaskReports(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(4, 1, 4, Blocks.FARMLAND);
        h.setBlock(5, 1, 4, Blocks.FARMLAND);
        h.setBlock(4, 2, 4, Blocks.CARROTS.defaultBlockState().setValue(CropBlock.AGE, 7));
        h.setBlock(5, 2, 4, Blocks.CARROTS.defaultBlockState().setValue(CropBlock.AGE, 7));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new FarmTask(h.absolutePos(new BlockPos(5, 2, 4)), 8, null, false), "farm");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.startsWith("harvested "), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void farmTaskNothingToDo(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new FarmTask(h.absolutePos(new BlockPos(5, 2, 5)), 8, null, false), "farm");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertTrue(
                result.summary.startsWith("nothing to harvest or plant within 8 blocks; "),
                "summary was " + result.summary);
        h.succeed();
    }

    /**
     * "Plant wheat" farmed a radius of three around the companion while the grass by the water lay farther off; the
     * failure now names the nearest soil to till, so the next call can go there.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aPassThatFindsNothingNamesTheNearestSoil(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 6; x++) {
            for (int z = 4; z <= 6; z++) {
                h.setBlock(x, 1, z, x == 5 && z == 5 ? Blocks.WATER : Blocks.GRASS_BLOCK);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 12, 2, 12);
        c.inventory().addItem(new ItemStack(Items.WOODEN_HOE));
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 8));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new FarmTask(h.absolutePos(new BlockPos(12, 2, 12)), 3, Items.WHEAT_SEEDS, true), "farm");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertTrue(
                result.summary.contains("the nearest soil next to water to till is at "),
                "the failure names where to farm: " + result.summary);
        // An explicit point limits the task to its radius even when other soil is nearby.
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        BlockPos here = h.absolutePos(new BlockPos(12, 2, 12));
        String farmHere = "{\"x\":" + here.getX() + ",\"y\":" + here.getY() + ",\"z\":" + here.getZ()
                + ",\"radius\":3,\"crop\":\"minecraft:wheat_seeds\"}";
        var started = tools.execute(new dev.friendai.agent.llm.model.ToolCall(
                "farm-test",
                "farm",
                com.google.gson.JsonParser.parseString(farmHere).getAsJsonObject(),
                farmHere,
                null));
        h.assertTrue(!started.error(), "farm at the companion's own point starts: " + started.content());
        Task farming = c.executionCoordinator().current().orElse(null);
        h.assertTrue(farming instanceof FarmTask, "the farm task runs: " + farming);
        for (int i = 0; i < 4 && c.executionCoordinator().current().orElse(null) == farming; i++) {
            c.executionCoordinator().tick();
        }
        h.assertTrue(
                c.executionCoordinator().current().orElse(null) != farming,
                "an empty pass at explicit coordinates must not move to nearby soil");
        String farmNearby = "{\"radius\":3,\"crop\":\"minecraft:wheat_seeds\"}";
        var nearbyStarted = tools.execute(new dev.friendai.agent.llm.model.ToolCall(
                "farm-nearby",
                "farm",
                com.google.gson.JsonParser.parseString(farmNearby).getAsJsonObject(),
                farmNearby,
                null));
        h.assertTrue(!nearbyStarted.error(), "farm around the companion starts: " + nearbyStarted.content());
        Task nearby = c.executionCoordinator().current().orElse(null);
        for (int i = 0; i < 4 && c.executionCoordinator().current().orElse(null) == nearby; i++) {
            c.executionCoordinator().tick();
        }
        h.assertTrue(
                nearby instanceof FarmTask && c.executionCoordinator().current().orElse(null) == nearby,
                "an unspecified centre follows nearby work");
        c.executionCoordinator().stop("test");
        // The preview the model tries first must not read as "there is no soil here" either.
        BlockPos at = h.absolutePos(new BlockPos(12, 2, 12));
        String json = "{\"x\":" + at.getX() + ",\"y\":" + at.getY() + ",\"z\":" + at.getZ()
                + ",\"radius\":3,\"crop\":\"minecraft:wheat_seeds\"}";
        var preview = GameTestToolRegistry.create(c, () -> 32)
                .bind(c)
                .execute(new dev.friendai.agent.llm.model.ToolCall(
                        "farm-test",
                        "plan_farm",
                        com.google.gson.JsonParser.parseString(json).getAsJsonObject(),
                        json,
                        null));
        h.assertTrue(
                preview.content().startsWith("nothing to do; the nearest soil next to water to till is at "),
                "the preview names where to farm: " + preview.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void tendStoresHarvestInChest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        wheatPlot(h, 4, 4, 5, 5, 7);
        h.setBlock(10, 2, 10, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(10, 2, 10))),
                "harvest chest should be directly visible");
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TendFarmTask(h.absolutePos(new BlockPos(5, 2, 5)), 8, 100), "tend_farm");
        Container chest = (Container) h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(10, 2, 10)));
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(countItem(chest, Items.WHEAT) > 0, "wheat not stored yet");
            h.assertTrue(c.inventory().countItem(Items.WHEAT_SEEDS) <= 64, "kept more than a stack of seeds");
            runner.stop("test");
            h.assertTrue(runner.current().isEmpty(), "tend_farm should stop");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void tendWithFullChestNotifiesOnce(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        wheatPlot(h, 4, 4, 5, 5, 7);
        h.setBlock(10, 2, 10, Blocks.CHEST);
        Container chest = (Container) h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(10, 2, 10)));
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            chest.setItem(slot, new ItemStack(Items.STONE, 64));
        }
        chest.setChanged();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(10, 2, 10))),
                "full harvest chest should be directly visible");
        Result result = new Result();
        c.executionCoordinator().setEventSink(result);
        c.executionCoordinator().start(new TendFarmTask(h.absolutePos(new BlockPos(5, 2, 5)), 8, 100), "tend_farm");
        int[] ticks = {0};
        h.succeedWhen(() -> {
            ticks[0]++;
            h.assertTrue(ticks[0] > 300, "waiting for two passes");
            h.assertValueEqual(result.notices.size(), 1, "notices " + result.notices);
            h.assertTrue(result.notices.get(0).contains("are full"), "notice was " + result.notices.get(0));
        });
    }

    @GameTest
    public void tendFarmRestores(GameTestHelper h) {
        Task task = TaskRestoreRegistry.restoreCheckpoint(new TaskState("tend_farm", "1,2,3,8"), null)
                .orElseThrow();
        h.assertValueEqual(task.type(), "tend_farm", "type");
        h.assertValueEqual(task.saveData(), "1,2,3,8", "save data");
        h.assertValueEqual(task.describe(), "tending the farm at 1 2 3 (radius 8)", "describe");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void bonemealGrowsPotatoes(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 4; x <= 6; x++) {
            h.setBlock(x, 1, 4, Blocks.FARMLAND);
            h.setBlock(x, 2, 4, Blocks.POTATOES.defaultBlockState().setValue(CropBlock.AGE, 0));
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        c.inventory().addItem(new ItemStack(Items.BONE_MEAL, 20));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new BonemealTask(h.absolutePos(new BlockPos(5, 2, 4)), 4, 20), "use_bonemeal");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.startsWith("used "), "summary was " + result.summary);
            boolean ripe = false;
            for (int x = 4; x <= 6; x++) {
                ripe |= h.getBlockState(new BlockPos(x, 2, 4)).getValue(CropBlock.AGE) == 7;
            }
            h.assertTrue(ripe, "no potato matured");
            h.assertTrue(c.inventory().countItem(Items.BONE_MEAL) < 20, "bone meal was not used");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void bonemealWithout(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new BonemealTask(h.absolutePos(new BlockPos(5, 2, 5)), 4, 5), "use_bonemeal");
        runner.tick();
        h.assertValueEqual(result.status, TaskStatus.FAILED, "status");
        h.assertValueEqual(result.summary, "You (the companion) have no minecraft:bone_meal", "summary");
        h.succeed();
    }

    private static int countItem(Container container, net.minecraft.world.item.Item item) {
        int total = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void farmPassSkipsHarvestWithoutRoom(GameTestHelper h) {
        GameTestSupport.platformAt(h, 260, 16);
        h.setBlock(4, 260, 4, Blocks.FARMLAND);
        h.setBlock(5, 260, 4, Blocks.FARMLAND);
        h.setBlock(4, 261, 4, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
        h.setBlock(5, 261, 4, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 261, 2);
        for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
            c.inventory().setItem(slot, new ItemStack(Items.STONE, 64));
        }
        FarmPass pass = new FarmPass(h.absolutePos(new BlockPos(5, 261, 4)), 8, null, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            h.assertTrue(
                    pass.report().harvested().isEmpty(),
                    "harvested " + pass.report().harvested());
            BlockState wheat = h.getBlockState(new BlockPos(4, 261, 4));
            h.assertTrue(wheat.is(Blocks.WHEAT) && wheat.getValue(CropBlock.AGE) == 7, "wheat untouched, was " + wheat);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void tendWithFullInventoryDoesNotHarvest(GameTestHelper h) {
        GameTestSupport.platformAt(h, 280, 16);
        h.setBlock(4, 280, 4, Blocks.FARMLAND);
        h.setBlock(5, 280, 4, Blocks.FARMLAND);
        h.setBlock(4, 281, 4, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
        h.setBlock(5, 281, 4, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
        h.setBlock(10, 281, 10, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 281, 2);
        for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
            c.inventory().setItem(slot, new ItemStack(Items.STONE, 64));
        }
        c.executionCoordinator().start(new TendFarmTask(h.absolutePos(new BlockPos(5, 281, 4)), 8, 100), "tend_farm");
        int[] ticks = {0};
        h.succeedWhen(() -> {
            ticks[0]++;
            h.assertTrue(ticks[0] > 200, "waiting for a couple of passes");
            BlockState first = h.getBlockState(new BlockPos(4, 281, 4));
            BlockState second = h.getBlockState(new BlockPos(5, 281, 4));
            h.assertTrue(first.is(Blocks.WHEAT) && first.getValue(CropBlock.AGE) == 7, "wheat untouched, was " + first);
            h.assertTrue(
                    second.is(Blocks.WHEAT) && second.getValue(CropBlock.AGE) == 7, "wheat untouched, was " + second);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void snapshotClassifiesField(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos[] ring = plot(h);
        h.setBlock(
                ring[0].getX(),
                2,
                ring[0].getZ(),
                Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
        h.setBlock(
                ring[1].getX(),
                2,
                ring[1].getZ(),
                Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 3));
        h.setBlock(8, 1, 5, Blocks.DIRT);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 5);
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 2));
        c.inventory().addItem(new ItemStack(Items.WOODEN_HOE));
        BlockPos center = h.absolutePos(new BlockPos(5, 2, 5));
        FarmSnapshot snapshot =
                FarmSnapshotBuilder.build(new TaskContext(c, h.getLevel()), center, 8, java.util.Set.of());

        List<FieldCell> ripe = snapshot.cells().stream()
                .filter(cell -> cell.kind() == CellKind.RIPE)
                .toList();
        h.assertValueEqual(ripe.size(), 1, "ripe cells " + ripe);
        h.assertValueEqual(ripe.get(0).seed(), "minecraft:wheat_seeds", "ripe seed");
        h.assertValueEqual(ripe.get(0).crop(), "minecraft:wheat", "ripe crop");
        h.assertValueEqual(ripe.get(0).dx(), ring[0].getX() - 5, "ripe dx relative to the centre");
        h.assertValueEqual(ripe.get(0).dy(), 0, "ripe dy relative to the centre");
        h.assertValueEqual(ripe.get(0).dz(), ring[0].getZ() - 5, "ripe dz relative to the centre");
        List<FieldCell> growing = snapshot.cells().stream()
                .filter(cell -> cell.kind() == CellKind.GROWING)
                .toList();
        h.assertValueEqual(growing.size(), 1, "growing cells " + growing);
        h.assertValueEqual(growing.get(0).age(), 3, "growing age");
        h.assertTrue(
                snapshot.cells().stream()
                        .anyMatch(cell -> cell.kind() == CellKind.EMPTY_SOIL && cell.soil() == Soil.FARMLAND),
                "an empty farmland cell");
        List<FieldCell> tillable = snapshot.cells().stream()
                .filter(cell -> cell.kind() == CellKind.TILLABLE)
                .toList();
        h.assertValueEqual(tillable.size(), 1, "tillable cells " + tillable);
        h.assertValueEqual(tillable.get(0).dx(), 3, "tillable dx");
        h.assertTrue(snapshot.hasHoe(), "hoe carried");
        h.assertValueEqual(snapshot.inventory().get("minecraft:wheat_seeds"), 2, "seed count");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void farmReplansWhenCropRemoved(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos[] ring = plot(h);
        for (int index : new int[] {0, 1}) {
            h.setBlock(
                    ring[index].getX(),
                    2,
                    ring[index].getZ(),
                    Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 5);
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 4));
        FarmPass pass = pass(h, 5, 2, 5, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        boolean[] removed = {false};
        h.succeedWhen(() -> {
            boolean done = pass.tick(ctx);
            if (!removed[0]) {
                removed[0] = true;
                h.setBlock(ring[1].getX(), 2, ring[1].getZ(), Blocks.AIR);
            }
            h.assertTrue(done, "pass not done yet");
            FarmReport report = pass.report();
            h.assertValueEqual(report.harvested().get("minecraft:wheat"), 1, "harvested wheat " + report.harvested());
            h.assertValueEqual(report.replanted(), 1, "replanted");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void farmStopsHarvestingWhenInventoryFull(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos[] ring = plot(h);
        for (int index : new int[] {0, 1, 2}) {
            h.setBlock(
                    ring[index].getX(),
                    2,
                    ring[index].getZ(),
                    Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 5);
        for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
            c.inventory().setItem(slot, new ItemStack(Items.STONE, 64));
        }
        FarmPass pass = pass(h, 5, 2, 5, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            h.assertTrue(
                    pass.report().harvested().isEmpty(),
                    "harvested " + pass.report().harvested());
            h.assertValueEqual(age(h, ring[0].getX(), 2, ring[0].getZ()), 7, "crop untouched");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void farmPrefersFoodCropWhenHungry(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        // Water hydrates the row: vanilla turns a dry farmland with nothing planted on it back into dirt on a random
        // tick, which can take a column out of the pass before it gets to it.
        h.setBlock(8, 1, 4, Blocks.WATER);
        for (int x = 4; x <= 7; x++) {
            h.setBlock(x, 1, 4, Blocks.FARMLAND);
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.hunger().load(10, 0.0F, 0.0F);
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 4));
        // Beetroot seeds, not carrots: a hungry companion eats carrots from its bag before it can plant them.
        c.inventory().addItem(new ItemStack(Items.BEETROOT_SEEDS, 4));
        FarmPass pass = pass(h, 5, 2, 4, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(pass.tick(ctx), "pass not done yet");
            for (int x = 4; x <= 7; x++) {
                h.assertTrue(
                        h.getBlockState(new BlockPos(x, 2, 4)).is(Blocks.BEETROOTS),
                        "beetroots at x=" + x + ", was " + h.getBlockState(new BlockPos(x, 2, 4)));
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void farmBonemealOption(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 1, 4, Blocks.FARMLAND);
        h.setBlock(5, 2, 4, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 3));
        h.setBlock(7, 1, 4, Blocks.FARMLAND);
        h.setBlock(7, 2, 4, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 3));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        c.inventory().addItem(new ItemStack(Items.BONE_MEAL, 8));
        FarmPass off = new FarmPass(h.absolutePos(new BlockPos(5, 2, 4)), 3, null, false, false);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(off.tick(ctx), "pass not done yet");
            h.assertValueEqual(c.inventory().countItem(Items.BONE_MEAL), 8, "bone meal untouched without the option");
            h.assertValueEqual(age(h, 5, 2, 4), 3, "crop untouched without the option");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void farmBonemealOptionUsesBoneMeal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 1, 4, Blocks.FARMLAND);
        h.setBlock(5, 2, 4, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 3));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        c.inventory().addItem(new ItemStack(Items.BONE_MEAL, 8));
        FarmPass on = new FarmPass(h.absolutePos(new BlockPos(5, 2, 4)), 3, null, false, true);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        h.succeedWhen(() -> {
            h.assertTrue(on.tick(ctx), "pass not done yet");
            h.assertTrue(age(h, 5, 2, 4) > 3, "crop did not grow");
            h.assertTrue(c.inventory().countItem(Items.BONE_MEAL) < 8, "bone meal was not used");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void planFarmIsReadOnly(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 1, 4, Blocks.FARMLAND);
        h.setBlock(5, 2, 4, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 3));
        BlockPos center = h.absolutePos(new BlockPos(5, 2, 4));
        String json =
                "{\"radius\":4,\"x\":" + center.getX() + ",\"y\":" + center.getY() + ",\"z\":" + center.getZ() + "}";
        dev.friendai.execution.tool.ToolResult r = GameTestToolRegistry.create(c, () -> 32)
                .bind(c)
                .execute(
                        new dev.friendai.agent.llm.model.ToolCall(
                                "1",
                                "plan_farm",
                                com.google.gson.JsonParser.parseString(json).getAsJsonObject(),
                                json,
                                null),
                        dev.friendai.execution.tool.AccessLevel.OWNER);
        h.assertTrue(!r.error() && r.content().contains("harvest"), "result was " + r.content());
        h.assertValueEqual(age(h, 5, 2, 4), 7, "crop still ripe");
        h.assertValueEqual(c.inventory().countItem(Items.WHEAT_SEEDS), 3, "inventory unchanged");
        h.assertTrue(
                c.executionCoordinator()
                        .current()
                        .filter(t -> t.type().equals("farm"))
                        .isEmpty(),
                "no farm task started");
        h.succeed();
    }
}
