package dev.friendai.test;

import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.inventory.minecraft.task.DropItemsTask;
import dev.friendai.features.inventory.minecraft.task.GiveItemsTask;
import dev.friendai.features.inventory.minecraft.task.PickupItemsTask;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.task.queue.CompanionGuardFacts;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public class ItemTaskTests {
    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary;
        Optional<TaskWorkResult> receipt = Optional.empty();

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onFinished(
                int id,
                long planId,
                String toolName,
                TaskStatus status,
                String summary,
                Optional<TaskWorkResult> receipt) {
            this.receipt = receipt;
            onFinished(id, toolName, status, summary);
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {}
    }

    private static ExecutionCoordinator runner(CompanionEntity c, Result result) {
        ExecutionCoordinator r = new ExecutionCoordinator(c, () -> 300, () -> false);
        r.setEventSink(result);
        return r;
    }

    private static ItemEntity dropItem(GameTestHelper h, double x, double y, double z, ItemStack stack) {
        Vec3 p = h.absoluteVec(new Vec3(x, y, z));
        ItemEntity e = new ItemEntity(h.getLevel(), p.x, p.y, p.z, stack);
        e.setDeltaMovement(Vec3.ZERO);
        h.getLevel().addFreshEntity(e);
        return e;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void pickupCollectsAllInRadius(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        dropItem(h, 5.5, 2, 2.5, new ItemStack(Items.COBBLESTONE, 3));
        dropItem(h, 2.5, 2, 6.5, new ItemStack(Items.OAK_LOG, 2));
        dropItem(h, 4.5, 2, 4.5, new ItemStack(Items.DIRT, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new PickupItemsTask(6), "pickup_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished yet");
            h.assertTrue(c.inventory().countItem(Items.COBBLESTONE) == 3, "cobblestone missing");
            h.assertTrue(c.inventory().countItem(Items.OAK_LOG) == 2, "logs missing");
            h.assertTrue(c.inventory().countItem(Items.DIRT) == 1, "dirt missing");
            h.assertTrue(result.summary.equals("picked up 6 items"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void pickupFilterTakesOnlyMatching(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        dropItem(h, 4.5, 2, 2.5, new ItemStack(Items.EGG, 3));
        ItemEntity cobblestone = dropItem(h, 2.5, 2, 5.5, new ItemStack(Items.COBBLESTONE, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new PickupItemsTask(6, ItemMatcher.parse("minecraft:egg").orElseThrow()), "pickup_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished yet");
            h.assertValueEqual(c.inventory().countItem(Items.EGG), 3, "eggs");
            h.assertTrue(!cobblestone.isRemoved(), "cobblestone should stay on the ground");
            h.assertTrue(result.summary.equals("picked up 3 items"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_32, maxTicks = 100)
    public void pickupIgnoresOutsideRadius(GameTestHelper h) {
        GameTestSupport.platform(h, 32);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ItemEntity far = dropItem(h, 25.5, 2, 2.5, new ItemStack(Items.COBBLESTONE, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new PickupItemsTask(6), "pickup_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished yet");
            h.assertTrue(result.summary.equals("picked up 0 items"), "summary was " + result.summary);
            h.assertTrue(!far.isRemoved(), "far item should be untouched");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void pickupTakesADropAboveMagma(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.setBlock(new BlockPos(5, 2, 5), Blocks.MAGMA_BLOCK);
        dropItem(h, 5.5, 3.0, 5.5, new ItemStack(Items.COBBLESTONE, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new PickupItemsTask(6), "pickup_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            // Magma hurts a companion standing on it but leaves an item alone: the drop is taken from a safe spot.
            h.assertValueEqual(c.inventory().countItem(Items.COBBLESTONE), 3, "the drop above the magma was not taken");
            h.assertTrue(result.summary.equals("picked up 3 items"), "summary was " + result.summary);
            h.assertTrue(
                    !c.blockPosition().equals(h.absolutePos(new BlockPos(5, 2, 5))),
                    "the companion stood in the magma to reach the drop");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void pickupSkipsUnreachableDrop(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        for (int x = 4; x <= 6; x++) {
            for (int y = 2; y <= 4; y++) {
                for (int z = 4; z <= 6; z++) {
                    h.setBlock(new BlockPos(x, y, z), x == 5 && y == 3 && z == 5 ? Blocks.AIR : Blocks.STONE);
                }
            }
        }
        dropItem(h, 5.5, 3.0, 5.5, new ItemStack(Items.COBBLESTONE, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new PickupItemsTask(6), "pickup_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.COBBLESTONE), 0, "took a sealed drop");
            h.assertTrue(result.summary.equals("picked up 0 items"), "summary was " + result.summary);
            h.assertValueEqual(cobblestoneAt(h, 5.5, 3.0, 5.5), 3, "the sealed drop must stay on the ground");
        });
    }

    /**
     * Cobblestone lying within a block of one test-relative point. A box around the drop, not around the companion:
     * the platforms are wider than the structures and neighbouring tests run beside this one.
     */
    private static int cobblestoneAt(GameTestHelper h, double x, double y, double z) {
        Vec3 p = h.absoluteVec(new Vec3(x, y, z));
        return h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(p, p).inflate(1.0)).stream()
                .filter(e -> e.getItem().is(Items.COBBLESTONE))
                .mapToInt(e -> e.getItem().getCount())
                .sum();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void giveDeliversAnItemHeldInTheMainHand(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 8.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        c.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STONE_AXE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new GiveItemsTask(ItemMatcher.parse("minecraft:stone_axe").orElseThrow(), 1), "give_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(c.getMainHandItem().isEmpty(), "the axe must leave the hand");
            h.assertTrue(result.summary.equals("gave 1 minecraft:stone_axe"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void giveRequiresCarriedStockEvenWithAMatchingDropAtItsFeet(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 8.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        ItemEntity onTheGround = dropItem(h, 3.2, 2, 2.5, new ItemStack(Items.STONE_AXE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new GiveItemsTask(ItemMatcher.parse("minecraft:stone_axe").orElseThrow(), 1), "give_items");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "delivery requires carried stock");
        h.assertFalse(onTheGround.isRemoved(), "the ground item remains for a separate pickup task");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void giveSplitsBetweenTheBagAndTheHand(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        // A stone axe does not stack: two of them are two slots, and the third is in the hand.
        c.inventory().addItem(new ItemStack(Items.STONE_AXE));
        c.inventory().addItem(new ItemStack(Items.STONE_AXE));
        c.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STONE_AXE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new GiveItemsTask(ItemMatcher.parse("minecraft:stone_axe").orElseThrow(), 3), "give_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.equals("gave 3 minecraft:stone_axe"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void strictTransferKeepsTheReservedShare(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.STONE_AXE));
        c.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.STONE_AXE));
        GiveItemsTask task =
                new GiveItemsTask(ItemMatcher.parse("minecraft:stone_axe").orElseThrow(), 1, 1, true);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task, "give_items");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.STONE_AXE), 0, "one axe came from the bag");
            h.assertValueEqual(c.getOffhandItem().getCount(), 1, "the reserved axe stays in the offhand");
            List<ItemEntity> drops = h
                    .getLevel()
                    .getEntitiesOfClass(ItemEntity.class, new AABB(owner.blockPosition()).inflate(8))
                    .stream()
                    .filter(entity -> entity.getItem().is(Items.STONE_AXE))
                    .toList();
            h.assertValueEqual(
                    drops.stream()
                            .mapToInt(entity -> entity.getItem().getCount())
                            .sum(),
                    1,
                    "one owner share");
            TaskWorkResult work = task.workResult().orElseThrow();
            h.assertValueEqual(
                    work.lines(),
                    List.of(
                            new TaskWorkResult.Line("minecraft:stone_axe", 1, 1, TaskWorkResult.Evidence.HANDED_OVER),
                            new TaskWorkResult.Line("minecraft:stone_axe", 1, 1, TaskWorkResult.Evidence.CARRIED)),
                    "actual transfer and retained share stay distinct");
            h.assertValueEqual(owner.getInventory().countItem(Items.STONE_AXE), 0, "a drop is not pickup proof");
            drops.forEach(drop -> {
                drop.setPickUpDelay(0);
                drop.playerTouch(owner);
            });
            h.assertValueEqual(owner.getInventory().countItem(Items.STONE_AXE), 1, "owner picked up the axe");
            h.assertValueEqual(c.getOffhandItem().getCount(), 1, "pickup does not spend the retained axe");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void trustedQueuedDeliveryStillGoesToTheOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.onlinePlayer(h, "give-owner", 5.5, 2, 3.5, true);
        var requester = GameTestSupport.onlinePlayer(h, "give-requester", 1.5, 2, 3.5, true);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        c.setOwner(owner.id());
        c.inventory().addItem(new ItemStack(Items.CARROT, 5));
        var runner = c.executionCoordinator();
        runner.setPaused(true);
        var events = new Result();
        runner.setEventSink(events);
        var executor = GameTestToolRegistry.create(c, () -> 8).bind(c);
        String raw = "{\"item\":\"minecraft:carrot\",\"count\":2,\"retain\":4,\"strict\":true}";
        var args = JsonParser.parseString(raw).getAsJsonObject();
        var call = new ToolCall("delivery", "give_items", args, raw, null);
        var guest = new Caller(requester.id(), "", AccessLevel.GUEST);
        h.assertTrue(executor.execute(call, guest).error(), "a guest cannot queue a handover");
        h.assertValueEqual(runner.queue().jobCount(), 0, "denied work leaves the queue untouched");

        GameTestSupport.runtime(h)
                .memory()
                .book(owner.id())
                .setTrusted(requester.id(), requester.player().getName().getString(), true, h.getTick());
        var trusted = new Caller(requester.id(), "", AccessLevel.TRUSTED);
        h.assertTrue(!executor.execute(call, trusted).error(), "the trusted caller may request delivery to the owner");
        var job = runner.queue().jobs().getFirst();
        h.assertValueEqual(job.principal(), requester.id(), "queued work keeps the authenticated requester");
        h.assertValueEqual(job.args(), args, "the queue preserves count, retained share and strictness");
        runner.setPaused(false);
        for (int i = 0; i < 8 && events.status == null; i++) runner.tick();

        h.assertValueEqual(events.status, TaskStatus.FAILED, "queued strict delivery refuses short stock");
        var refused = events.receipt.orElseThrow();
        h.assertValueEqual(refused.reasonCode(), "insufficient_stock", "queued failure identifies the shortage");
        h.assertTrue(
                refused.lines().stream()
                        .noneMatch(row -> row.evidence() == TaskWorkResult.Evidence.HANDED_OVER && row.verified() > 0),
                "strict shortage delivers nothing");
        h.assertValueEqual(c.inventory().countItem(Items.CARROT), 5, "short stock remains carried");

        c.inventory().addItem(new ItemStack(Items.CARROT));
        events.status = null;
        h.assertTrue(!executor.execute(call, trusted).error(), "the same order can run with enough stock");
        for (int i = 0; i < 8 && events.status == null; i++) runner.tick();

        h.assertValueEqual(events.status, TaskStatus.SUCCESS, "the admitted delivery completed");
        h.assertValueEqual(c.inventory().countItem(Items.CARROT), 4, "the companion keeps the retained share");
        h.assertValueEqual(
                events.receipt.orElseThrow().lines(),
                List.of(
                        new TaskWorkResult.Line("minecraft:carrot", 2, 2, TaskWorkResult.Evidence.HANDED_OVER),
                        new TaskWorkResult.Line("minecraft:carrot", 4, 4, TaskWorkResult.Evidence.CARRIED)),
                "the receipt measures transfer and reserve independently");
        ItemEntity handover = h.getLevel()
                .getEntitiesOfClass(
                        ItemEntity.class,
                        c.getBoundingBox().inflate(4),
                        drop -> drop.getItem().is(Items.CARROT))
                .getFirst();
        h.assertTrue(
                handover.getDeltaMovement().dot(owner.player().position().subtract(handover.position())) > 0,
                "the delivery goes toward the owner");
        h.assertTrue(
                handover.getDeltaMovement().dot(requester.player().position().subtract(handover.position())) < 0,
                "the requester cannot redirect the delivery");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void strictTransferRefusesWhenReservedStockIsMissing(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.STONE_AXE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        GiveItemsTask task =
                new GiveItemsTask(ItemMatcher.parse("minecraft:stone_axe").orElseThrow(), 1, 1, true);
        runner.start(task, "give_items");
        runner.tick();

        h.assertTrue(result.status == TaskStatus.FAILED, "strict transfer needs the requested item plus its reserve");
        h.assertValueEqual(task.workResult().orElseThrow().reasonCode(), "insufficient_stock", "typed delivery cause");
        h.assertValueEqual(c.inventory().countItem(Items.STONE_AXE), 1, "the available axe remains carried");
        h.assertValueEqual(
                h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(owner.blockPosition()).inflate(8)).stream()
                        .filter(entity -> entity.getItem().is(Items.STONE_AXE))
                        .mapToInt(entity -> entity.getItem().getCount())
                        .sum(),
                0,
                "short stock never creates a partial strict handover");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_24, maxTicks = 900)
    public void strictTransferDoesNotSpendItemsWhileTheOwnerIsUnreachable(GameTestHelper h) {
        int surfaceY = 120;
        GameTestSupport.platformAt(h, surfaceY, 24);
        for (int y = surfaceY + 1; y <= surfaceY + 5; y++) {
            for (int z = 0; z <= 24; z++) {
                h.setBlock(new BlockPos(12, y, z), Blocks.BEDROCK);
            }
            for (int x = 0; x <= 24; x++) {
                h.setBlock(new BlockPos(x, y, 0), Blocks.BEDROCK);
                h.setBlock(new BlockPos(x, y, 24), Blocks.BEDROCK);
            }
            for (int z = 0; z <= 24; z++) {
                h.setBlock(new BlockPos(0, y, z), Blocks.BEDROCK);
                h.setBlock(new BlockPos(24, y, z), Blocks.BEDROCK);
            }
        }
        for (int x = 0; x <= 24; x++) {
            for (int z = 0; z <= 24; z++) h.setBlock(new BlockPos(x, surfaceY + 6, z), Blocks.BEDROCK);
        }
        h.assertTrue(
                h.getBlockState(new BlockPos(12, surfaceY + 5, 12)).is(Blocks.BEDROCK),
                "the route barrier reaches above the companion");
        h.assertTrue(
                h.getBlockState(new BlockPos(12, surfaceY + 6, 4)).is(Blocks.BEDROCK),
                "the enclosure roof prevents a climb-over route");
        BlockPos gapFeet = new BlockPos(12, surfaceY + 1, 12);
        BlockPos gapHead = new BlockPos(12, surfaceY + 2, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 18.5, surfaceY + 1, 12.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 4, surfaceY + 1, 12);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.OAK_LOG, 2));
        GiveItemsTask task =
                new GiveItemsTask(ItemMatcher.parse("minecraft:oak_log").orElseThrow(), 1, 1, true);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task, "give_items");
        boolean[] opened = {false};

        TaskTrace.of(h, runner, c).succeedWhen(() -> {
            runner.tick();
            if (!opened[0] && task.waitingTicks() >= 20) {
                h.setBlock(gapFeet, Blocks.AIR);
                h.setBlock(gapHead, Blocks.AIR);
                opened[0] = true;
            }
            if (result.status == null) {
                h.assertValueEqual(c.inventory().countItem(Items.OAK_LOG), 2, "the bag is unchanged while blocked");
                h.assertValueEqual(droppedLogs(h, owner), 0, "no handover exists before a valid approach");
            }
            h.assertTrue(result.status == TaskStatus.SUCCESS, "strict transfer did not resume: " + result.summary);
            h.assertTrue(opened[0], "the route was not held blocked before opening");
            h.assertValueEqual(c.inventory().countItem(Items.OAK_LOG), 1, "one log remains reserved");
            h.assertValueEqual(droppedLogs(h, owner), 1, "exactly one log reaches the owner");
            ItemEntity drop = h
                    .getLevel()
                    .getEntitiesOfClass(ItemEntity.class, new AABB(owner.blockPosition()).inflate(8))
                    .stream()
                    .filter(entity -> entity.getItem().is(Items.OAK_LOG))
                    .findFirst()
                    .orElseThrow();
            drop.setPickUpDelay(0);
            drop.playerTouch(owner);
            h.assertValueEqual(
                    owner.getInventory().countItem(Items.OAK_LOG), 1, "the owner picked up the delivered log");
            h.assertValueEqual(c.inventory().countItem(Items.OAK_LOG), 1, "owner pickup leaves the reserve intact");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void legacyGiveStillTransfersAnOffhandItem(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        c.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.STONE_AXE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new GiveItemsTask(ItemMatcher.parse("minecraft:stone_axe").orElseThrow(), 1), "give_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(c.getOffhandItem().isEmpty(), "legacy delivery still takes the offhand stack");
            h.assertValueEqual(droppedItemCount(h, owner, Items.STONE_AXE), 1, "one axe was dropped");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void legacyGiveStillTransfersAnAvailablePartialShare(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.OAK_LOG, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new GiveItemsTask(ItemMatcher.parse("minecraft:oak_log").orElseThrow(), 3), "give_items");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "legacy partial transfer failed: " + result.summary);
            h.assertTrue(result.summary.equals("gave 2 minecraft:oak_log"), result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.OAK_LOG), 0, "legacy transfer gave its available share");
            h.assertValueEqual(droppedLogs(h, owner), 2, "legacy transfer still hands over what it has");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void giveReportsAMissingStackInPlainWords(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 8.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new GiveItemsTask(ItemMatcher.parse("minecraft:stone_axe").orElseThrow(), 1), "give_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "expected a failure: " + result.status);
            h.assertTrue(
                    result.summary.equals("You (the companion) don't have minecraft:stone_axe"),
                    "summary was " + result.summary);
        });
    }

    /**
     * A `delivered` goal criterion asks whether the owner has the item. The companion's own drop at their feet is
     * the evidence while it lies there; once it is gone the criterion has nothing to stand on again.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void deliveredCriterionIsMetByTheCompanionsOwnDrop(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 4.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.STONE_AXE));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new GiveItemsTask(ItemMatcher.parse("minecraft:stone_axe").orElseThrow(), 1), "give_items");
        boolean[] discarded = {false};
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(owner.getInventory().countItem(Items.STONE_AXE), 0, "the owner did not pick it up");
            if (!discarded[0]) {
                List<ItemEntity> drops = h
                        .getLevel()
                        .getEntitiesOfClass(ItemEntity.class, new AABB(owner.blockPosition()).inflate(8))
                        .stream()
                        .filter(e -> e.isAlive() && e.getItem().is(Items.STONE_AXE))
                        .toList();
                h.assertFalse(drops.isEmpty(), "nothing was dropped for the owner");
                h.assertTrue(
                        new CompanionGuardFacts(c).ownerCountItems("minecraft:stone_axe") >= 1,
                        "a drop at the owner's feet is not counted as a delivery");
                drops.forEach(ItemEntity::discard);
                discarded[0] = true;
            }
            CompanionGuardFacts afterwards = new CompanionGuardFacts(c);
            afterwards.refresh();
            h.assertValueEqual(
                    afterwards.ownerCountItems("minecraft:stone_axe"),
                    0,
                    "a drop that is no longer in the world proves nothing");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void giveDropsTowardOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 8.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.OAK_LOG, 10));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new GiveItemsTask(ItemMatcher.parse("minecraft:oak_log").orElseThrow(), 4), "give_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished yet");
            int dropped = h
                    .getLevel()
                    .getEntitiesOfClass(ItemEntity.class, new AABB(owner.blockPosition()).inflate(8))
                    .stream()
                    .filter(e -> e.getItem().is(Items.OAK_LOG))
                    .mapToInt(e -> e.getItem().getCount())
                    .sum();
            h.assertTrue(dropped == 4, "dropped " + dropped);
            h.assertTrue(c.inventory().countItem(Items.OAK_LOG) == 6, "should have 6 left");
            h.assertTrue(result.summary.equals("gave 4 minecraft:oak_log"), "summary was " + result.summary);
        });
    }

    /**
     * Giving is a delivery, not a collection: holding the items is not the outcome. With the owner twelve blocks
     * away the job keeps running and the bag untouched; it only ends once the companion is close enough to hand the
     * items over, and the drop lands at the owner rather than at the companion.
     */
    @GameTest(structure = GameTestArenas.ARENA_24, maxTicks = 1000)
    public void givingWaitsUntilTheItemsReachTheOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 20);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 14, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.OAK_LOG, 6));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new GiveItemsTask(ItemMatcher.parse("minecraft:oak_log").orElseThrow(), 6), "give_items");
        runner.tick();
        h.assertTrue(result.status == null, "the job must not finish while the owner is far: " + result.summary);
        h.assertValueEqual(c.inventory().countItem(Items.OAK_LOG), 6, "the logs are carried, not delivered");
        h.assertValueEqual(droppedLogs(h, owner), 0, "nothing has reached the owner yet");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "the delivery did not finish: " + result.status);
            h.assertValueEqual(c.inventory().countItem(Items.OAK_LOG), 0, "delivered logs leave the bag");
            h.assertTrue(c.distanceTo(owner) <= 6.0, "handed over " + c.distanceTo(owner) + " blocks away");
            h.assertValueEqual(droppedLogs(h, owner), 6, "the owner did not get the logs");
            h.assertTrue(result.summary.equals("gave 6 minecraft:oak_log"), "summary was " + result.summary);
        });
    }

    /** Oak logs lying within four blocks of the owner: what the delivery actually handed over. */
    private static int droppedLogs(GameTestHelper h, ServerPlayer owner) {
        return h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(owner.blockPosition()).inflate(4)).stream()
                .filter(e -> e.getItem().is(Items.OAK_LOG))
                .mapToInt(e -> e.getItem().getCount())
                .sum();
    }

    private static int droppedItemCount(GameTestHelper h, ServerPlayer owner, Item item) {
        return h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(owner.blockPosition()).inflate(8)).stream()
                .filter(entity -> entity.getItem().is(item))
                .mapToInt(entity -> entity.getItem().getCount())
                .sum();
    }

    @GameTest
    public void giveWithoutItemFails(GameTestHelper h) {
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 3, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new GiveItemsTask(ItemMatcher.parse("minecraft:diamond").orElseThrow(), 1), "give_items");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail");
        h.assertTrue(
                result.summary.equals("You (the companion) don't have minecraft:diamond"),
                "summary was " + result.summary);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void giveAcceptsTag(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 5.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.BIRCH_PLANKS, 3));
        c.inventory().addItem(new ItemStack(Items.SPRUCE_PLANKS, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new GiveItemsTask(ItemMatcher.parse("#minecraft:planks").orElseThrow(), 4), "give_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished yet");
            h.assertTrue(result.summary.equals("gave 4 #minecraft:planks"), "summary was " + result.summary);
            int left =
                    c.inventory().countItem(Items.BIRCH_PLANKS) + c.inventory().countItem(Items.SPRUCE_PLANKS);
            h.assertTrue(left == 1, "should have 1 plank left, had " + left);
        });
    }

    @GameTest
    public void itemMatcherParsing(GameTestHelper h) {
        h.assertTrue(ItemMatcher.parse("nonsense:item").isEmpty(), "unknown id must not parse");
        h.assertTrue(
                ItemMatcher.parse(" oak_log ").orElseThrow().label().equals("minecraft:oak_log"), "label normalized");
        h.assertTrue(
                ItemMatcher.parse("#minecraft:wool").orElseThrow().test(new ItemStack(Items.WOOL.red())),
                "tag matches");
        h.assertTrue(
                !ItemMatcher.parse("minecraft:oak_log").orElseThrow().test(ItemStack.EMPTY), "empty never matches");
        h.succeed();
    }

    @GameTest
    public void inventoryOpsRemoveAcrossSlots(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ItemMatcher matcher = ItemMatcher.parse("minecraft:cobbled_deepslate").orElseThrow();
        c.inventory().setItem(0, new ItemStack(Items.COBBLED_DEEPSLATE, 40));
        c.inventory().setItem(5, new ItemStack(Items.COBBLED_DEEPSLATE, 30));
        List<ItemStack> removed = InventoryOps.remove(c.inventory(), matcher, 50);
        int total = removed.stream().mapToInt(ItemStack::getCount).sum();
        h.assertTrue(total == 50, "removed " + total);
        h.assertTrue(
                removed.stream().allMatch(s -> s.getCount() <= s.getMaxStackSize()), "a stack went over its limit");
        h.assertTrue(InventoryOps.count(c.inventory(), matcher) == 20, "should have 20 left");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void insertOrDropSpillsLeftover(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        for (int i = 0; i < c.inventory().getContainerSize(); i++) {
            c.inventory().setItem(i, new ItemStack(Items.STONE, 64));
        }
        InventoryOps.insertOrDrop(c, new ItemStack(Items.PRISMARINE, 5));
        h.assertTrue(c.inventory().countItem(Items.PRISMARINE) == 0, "a full inventory must take nothing");
        int dropped = h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(c.blockPosition()).inflate(2)).stream()
                .filter(e -> e.getItem().is(Items.PRISMARINE))
                .mapToInt(e -> e.getItem().getCount())
                .sum();
        h.assertTrue(dropped == 5, "dropped " + dropped);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void dropById(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.GRANITE, 10));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new DropItemsTask(ItemMatcher.parse("minecraft:granite").orElseThrow(), 7), "drop_items");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.SUCCESS, "should succeed");
        h.assertTrue(result.summary.equals("dropped 7 minecraft:granite"), "summary was " + result.summary);
        h.assertTrue(c.inventory().countItem(Items.GRANITE) == 3, "should have 3 left");
        int dropped = h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(c.blockPosition()).inflate(2)).stream()
                .filter(e -> e.getItem().is(Items.GRANITE))
                .mapToInt(e -> e.getItem().getCount())
                .sum();
        h.assertTrue(dropped == 7, "dropped " + dropped);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void dropByTag(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.WOOL.white(), 2));
        c.inventory().addItem(new ItemStack(Items.WOOL.lime(), 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new DropItemsTask(ItemMatcher.parse("#minecraft:wool").orElseThrow(), 4), "drop_items");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.SUCCESS, "should succeed");
        h.assertTrue(result.summary.equals("dropped 4 #minecraft:wool"), "summary was " + result.summary);
        int left = c.inventory().countItem(Items.WOOL.white()) + c.inventory().countItem(Items.WOOL.lime());
        h.assertTrue(left == 1, "should have 1 wool left, had " + left);
        h.succeed();
    }

    @GameTest
    public void dropNothingFails(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new DropItemsTask(ItemMatcher.parse("minecraft:andesite").orElseThrow(), 1), "drop_items");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "should fail");
        h.assertTrue(
                result.summary.equals("You (the companion) don't have minecraft:andesite"),
                "summary was " + result.summary);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void ownDropsAreNotCollectedAfterTheDelay(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.TERRACOTTA, 5));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new DropItemsTask(ItemMatcher.parse("minecraft:terracotta").orElseThrow(), 5), "drop_items");
        int[] ticks = {0};
        h.succeedWhen(() -> {
            ticks[0]++;
            if (ticks[0] == 120) {
                runner.start(new PickupItemsTask(6), "pickup_items");
            }
            runner.tick();
            h.assertTrue(ticks[0] >= 121, "waiting for the pickup delay to expire");
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(result.summary.equals("picked up 0 items"), "summary was " + result.summary);
            h.assertTrue(
                    c.inventory().countItem(Items.TERRACOTTA) == 0,
                    "picked its own drop back up after the pickup delay expired");
            int onGround =
                    h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(c.blockPosition()).inflate(6)).stream()
                            .filter(e -> e.getItem().is(Items.TERRACOTTA))
                            .mapToInt(e -> e.getItem().getCount())
                            .sum();
            h.assertTrue(onGround == 5, "on the ground " + onGround);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void droppedItemsAreNotPickedUpBack(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.POLISHED_DIORITE, 5));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new DropItemsTask(
                        ItemMatcher.parse("minecraft:polished_diorite").orElseThrow(), 5),
                "drop_items");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.SUCCESS, "drop should succeed");
        runner.start(new PickupItemsTask(6), "pickup_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished yet");
            h.assertTrue(result.summary.equals("picked up 0 items"), "summary was " + result.summary);
            h.assertTrue(c.inventory().countItem(Items.POLISHED_DIORITE) == 0, "must not pick its own drop back up");
            int onGround =
                    h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(c.blockPosition()).inflate(4)).stream()
                            .filter(e -> e.getItem().is(Items.POLISHED_DIORITE))
                            .mapToInt(e -> e.getItem().getCount())
                            .sum();
            h.assertTrue(onGround == 5, "on the ground " + onGround);
        });
    }
}
