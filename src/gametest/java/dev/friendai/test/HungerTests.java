package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.features.navigation.minecraft.task.GoToTask;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.features.survival.minecraft.HungerWatcher;
import dev.friendai.features.survival.minecraft.task.GetFoodTask;
import dev.friendai.foundation.body.HungerModel;
import dev.friendai.foundation.movement.PaceMode;
import dev.friendai.server.agent.perception.PerceptionBuilder;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.world.block.BlockBreaker;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Hunger on the entity: exhaustion sources, eating, owner throws, starvation, no passive regen, texts and save data. */
public class HungerTests {
    @GameTest
    public void eatingAndCombatShareOneLiveController(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 1, 2, 1);
        h.assertTrue(
                companion.eatingController() == companion.combatController(),
                "eating must arbitrate through the one live combat controller");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void queueFreezesForFoodAndResumes(GameTestHelper h) {
        GameTestSupport.platformAt(h, 260, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 261, 2);
        c.hunger().load(3, 0.0f, 0.0f);
        c.hungerWatcher().setAutoDelayTicks(0);
        boolean[] foodInterrupted = {false};
        c.executionCoordinator().setEventSink(new TaskEventSink() {
            @Override
            public void onFinished(int id, String tool, TaskStatus status, String summary) {
                if (tool.equals(HungerWatcher.GET_FOOD_TOOL)) foodInterrupted[0] = true;
            }

            @Override
            public void onCancelled(int id, String tool, String reason) {}
        });
        c.executionCoordinator()
                .enqueue(
                        new QueuedStep(
                                "stay",
                                new com.google.gson.JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of()),
                        ctx -> new StayTask());
        h.succeedWhen(() -> {
            h.assertTrue(foodInterrupted[0], "the starvation task did not interrupt the queued job");
            h.assertTrue(
                    c.executionCoordinator()
                            .current()
                            .map(task -> task.type().equals("stay"))
                            .orElse(false),
                    "the queued task did not resume: "
                            + c.executionCoordinator()
                                    .current()
                                    .map(dev.friendai.task.Task::type)
                                    .orElse("none"));
            h.assertTrue(c.executionCoordinator().queue().jobCount() == 1, "the queued job was dropped");
            h.assertTrue(
                    c.executionCoordinator().queue().jobs().getFirst().state()
                            == dev.friendai.execution.queue.JobState.RUNNING,
                    "the queued job did not return to RUNNING");
        });
    }

    private static void assertClose(GameTestHelper h, float actual, float expected, String what) {
        h.assertTrue(Math.abs(actual - expected) < 1e-4f, what + " was " + actual + ", expected " + expected);
    }

    /** An item entity thrown by {@code thrower}, as a player drop would be. */
    private static ItemEntity dropOwned(
            GameTestHelper h, ServerPlayer thrower, double x, double y, double z, ItemStack stack) {
        Vec3 p = h.absoluteVec(new Vec3(x, y, z));
        ItemEntity entity = new ItemEntity(h.getLevel(), p.x, p.y, p.z, stack);
        entity.setDeltaMovement(Vec3.ZERO);
        entity.setThrower(thrower);
        entity.setNoPickUpDelay();
        h.getLevel().addFreshEntity(entity);
        return entity;
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void miningAddsExhaustion(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        TaskContext context = new TaskContext(c, h.getLevel());
        int broken = 0;
        for (int x = 0; x <= 4; x++) {
            for (int z = 1; z <= 3; z += 2) {
                BlockPos target = h.absolutePos(new BlockPos(x, 2, z));
                h.setBlock(x, 2, z, Blocks.SHORT_GRASS);
                BlockBreaker breaker = new BlockBreaker(target, state -> state.is(Blocks.SHORT_GRASS));
                BlockBreaker.State state;
                int guard = 0;
                do {
                    state = breaker.tick(context);
                    h.assertTrue(++guard < 200, "block " + target + " not broken, state " + state);
                } while (state != BlockBreaker.State.BROKEN);
                broken++;
            }
        }
        h.assertTrue(broken == 10, "broke " + broken + " blocks, expected 10");
        assertClose(h, c.hunger().exhaustion(), 0.05f, "exhaustion after 10 blocks");
        h.succeed();
    }

    @GameTest
    public void hitTakenAddsExhaustion(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.hurtServer(h.getLevel(), h.getLevel().damageSources().generic(), 1.0f);
        assertClose(h, c.hunger().exhaustion(), 0.1f, "exhaustion after taking a hit");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 240)
    public void starvationFollowsDifficulty(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.hunger().load(0, 0.0f, 0.0f);
        c.setHealth(5.0f);
        Difficulty difficulty = h.getLevel().getDifficulty();
        float expected = switch (difficulty) {
            case PEACEFUL, EASY -> 5.0f;
            case NORMAL, HARD -> 3.0f;
        };
        h.runAfterDelay(170, () -> {
            assertClose(h, c.getHealth(), expected, "health after 160 ticks on " + difficulty);
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 240, environment = "friendai-gametest:hunger_disabled")
    public void disablingHungerFeedsAnExistingCompanionWithoutDamageImmunity(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.companion.hungerEnabled = false;
        runtime.applyConfig(config);

        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.hunger().load(0, 0.0f, 24.0f);
        c.inventory().setItem(0, new ItemStack(Items.BREAD));
        c.hurtServer(h.getLevel(), h.getLevel().damageSources().generic(), 4.0f);
        assertClose(h, c.getHealth(), 16.0f, "damage with hunger disabled");
        h.runAfterDelay(170, () -> {
            h.assertValueEqual(c.syncedFood(), HungerModel.MAX_FOOD, "an existing hungry companion stays fed");
            h.assertValueEqual(c.inventory().countItem(Items.BREAD), 1, "ordinary food was consumed");
            h.assertTrue(c.getHealth() >= 16.0f, "the companion starved with hunger disabled");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void noPassiveRegenAnyMore(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setHealth(10.0f);
        c.hunger().load(10, 0.0f, 0.0f);
        Difficulty difficulty = h.getLevel().getDifficulty();
        h.runAfterDelay(400, () -> {
            if (difficulty == Difficulty.PEACEFUL) {
                // Peaceful refills the bar and then regenerates like vanilla, so the removed
                // phase-5 timer cannot be told apart from the hunger model here.
                h.succeed();
                return;
            }
            h.assertTrue(c.getHealth() == 10.0f, "health healed without food on " + difficulty + ": " + c.getHealth());
            h.succeed();
        });
    }

    @GameTest
    public void hungerInPerception(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.hunger().load(14, 0.0f, 0.0f);
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        String text = PerceptionBuilder.brief(
                        c,
                        new dev.friendai.server.agent.perception.PerceptionContext(
                                state.resourceCandidates(), state.settings(), state.freeTime()))
                .toPromptText();
        h.assertTrue(text.contains("Health: 20/20\nHunger: 14/20\n"), text);
        // Only the dedicated line: hunger must not leak into the equipment field as well. The Mode line names
        // hunger on purpose (what survival applies), so check that field, not the whole snapshot.
        String equipment = text.lines()
                .filter(line -> line.startsWith("Wearing:"))
                .findFirst()
                .orElseThrow();
        h.assertFalse(
                equipment.toLowerCase(java.util.Locale.ROOT).contains("hunger"),
                "hunger leaked into the equipment field:\n" + text);
        h.succeed();
    }

    @GameTest
    public void hungerSurvivesSave(GameTestHelper h) {
        CompanionEntity a = h.spawn(FriendaiEntities.COMPANION, 1, 2, 1);
        a.hunger().load(7, 2.5f, 1.5f);
        TagValueOutput out = TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        a.saveWithoutId(out);

        CompanionEntity b = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        b.load(TagValueInput.create(ProblemReporter.DISCARDING, h.getLevel().registryAccess(), out.buildResult()));
        h.assertTrue(b.hunger().food() == 7, "food was " + b.hunger().food());
        assertClose(h, b.hunger().saturation(), 2.5f, "saturation");
        assertClose(h, b.hunger().exhaustion(), 1.5f, "exhaustion");
        h.succeed();
    }

    @GameTest
    public void oldSaveLoadsFull(GameTestHelper h) {
        CompanionEntity a = h.spawn(FriendaiEntities.COMPANION, 1, 2, 1);
        a.hunger().load(3, 0.0f, 0.0f);
        TagValueOutput out = TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        a.saveWithoutId(out);
        CompoundTag tag = out.buildResult();
        h.assertTrue(a.hunger().food() == 3, "the saved companion should be hungry");
        tag.remove("Food");
        tag.remove("Saturation");
        tag.remove("Exhaustion");

        CompanionEntity b = h.spawn(FriendaiEntities.COMPANION, 3, 2, 3);
        b.load(TagValueInput.create(ProblemReporter.DISCARDING, h.getLevel().registryAccess(), tag));
        h.assertTrue(
                b.hunger().food() == HungerModel.MAX_FOOD,
                "food was " + b.hunger().food());
        assertClose(h, b.hunger().saturation(), 5.0f, "saturation");
        assertClose(h, b.hunger().exhaustion(), 0.0f, "exhaustion");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void eatingRestoresFoodNotHealth(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.hunger().load(10, 0.0f, 0.0f);
        c.inventory().addItem(new ItemStack(Items.BREAD));
        h.runAfterDelay(120, () -> {
            h.assertValueEqual(c.inventory().countItem(Items.BREAD), 0, "bread was not eaten");
            h.assertValueEqual(c.hunger().food(), 15, "food after bread");
            h.assertTrue(c.getHealth() == 20.0f, "eating changed health to " + c.getHealth());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void eatsAtFood14(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.hunger().load(14, 0.0f, 0.0f);
        c.inventory().addItem(new ItemStack(Items.BREAD));
        h.succeedWhen(() -> h.assertTrue(
                c.inventory().countItem(Items.BREAD) == 0,
                "bread not eaten at food 14: food " + c.hunger().food() + ", state "
                        + c.combatController().state()));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 150)
    public void doesNotEatWhenFull(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.hunger().load(18, 0.0f, 0.0f);
        c.inventory().addItem(new ItemStack(Items.BREAD));
        h.runAfterDelay(120, () -> {
            h.assertValueEqual(c.inventory().countItem(Items.BREAD), 1, "bread eaten at food 18 with full health");
            h.assertValueEqual(c.hunger().food(), 18, "food");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void choosesFoodThatFits(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.hunger().load(16, 0.0f, 0.0f);
        // Hurt so the food 16-17 reflex starts eating; only 4 food points fit in the bar.
        c.setHealth(15.0f);
        c.inventory().addItem(new ItemStack(Items.COOKED_BEEF));
        c.inventory().addItem(new ItemStack(Items.CARROT));
        h.runAfterDelay(120, () -> {
            h.assertValueEqual(c.inventory().countItem(Items.CARROT), 0, "the carrot was not eaten");
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_BEEF), 1, "the steak was eaten");
            h.assertValueEqual(c.hunger().food(), 19, "food after the carrot");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void ownerThrownAppleCollected(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        ServerPlayer owner = GameTestSupport.liveMockPlayer(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        ItemEntity apple = dropOwned(h, owner, 4.5, 2, 2.5, new ItemStack(Items.APPLE, 2));
        h.succeedWhen(() -> {
            h.assertTrue(
                    c.inventory().countItem(Items.APPLE) == 2,
                    "the owner's apple was not collected: inventory "
                            + c.inventory().countItem(Items.APPLE) + ", on the ground " + apple.getItem() + ", removed "
                            + apple.isRemoved());
            h.assertTrue(apple.isRemoved(), "the collected item entity is still there");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void strangerThrownItemIgnored(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        ServerPlayer owner = GameTestSupport.liveMockPlayer(h);
        ServerPlayer stranger = GameTestSupport.liveMockPlayer(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        ItemEntity apple = dropOwned(h, stranger, 4.5, 2, 2.5, new ItemStack(Items.APPLE, 2));
        h.runAfterDelay(60, () -> {
            h.assertValueEqual(c.inventory().countItem(Items.APPLE), 0, "a stranger's item was collected");
            h.assertTrue(!apple.isRemoved(), "a stranger's item was removed");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void ownerThrowIntoFullInventory(GameTestHelper h) {
        GameTestSupport.platform(h, 10);
        ServerPlayer owner = GameTestSupport.liveMockPlayer(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        for (int i = 0; i < c.inventory().getContainerSize(); i++) {
            c.inventory().setItem(i, new ItemStack(Items.STONE, 64));
        }
        ItemEntity apples = dropOwned(h, owner, 4.5, 2, 2.5, new ItemStack(Items.APPLE, 64));
        h.runAfterDelay(60, () -> {
            h.assertValueEqual(c.inventory().countItem(Items.APPLE), 0, "a full inventory took apples");
            h.assertTrue(!apples.isRemoved(), "the leftover item entity was removed");
            h.assertValueEqual(apples.getItem().getCount(), 64, "apples left on the ground");
            int total =
                    h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(c.blockPosition()).inflate(6)).stream()
                            .filter(e -> e.getItem().is(Items.APPLE))
                            .mapToInt(e -> e.getItem().getCount())
                            .sum();
            h.assertValueEqual(total, 64, "total apples in the world");
            h.succeed();
        });
    }

    // Getting food: on request (GetFoodTask) and by the hunger watcher when starving.

    /** Records the notices and the outcomes of the get_food runs for the food tests. */
    private static final class FoodListener implements TaskEventSink {
        private final CompanionEntity companion;
        final List<String> notices = java.util.Collections.synchronizedList(new ArrayList<>());
        final List<String> events = java.util.Collections.synchronizedList(new ArrayList<>());
        final List<dev.friendai.execution.log.TaskLogEvent> decisions =
                java.util.Collections.synchronizedList(new ArrayList<>());
        volatile TaskStatus status;
        volatile String summary = "";
        volatile int getFoodRuns;
        volatile int getFoodSuccesses;
        volatile int breadAtFinish = -1;

        FoodListener(CompanionEntity companion) {
            this.companion = companion;
        }

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
            events.add(toolName + ":" + status);
            if (toolName.equals("get_food")) {
                getFoodRuns++;
                if (status == TaskStatus.SUCCESS) {
                    getFoodSuccesses++;
                    // The reflex eats at once; the bread is only in the inventory at the moment the task ends.
                    breadAtFinish = companion.inventory().countItem(Items.BREAD);
                }
            }
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            events.add(toolName + ":cancelled:" + reason);
        }

        @Override
        public void onNotice(String text) {
            notices.add(text);
        }

        @Override
        public void onDiagnostic(dev.friendai.execution.log.TaskLogEvent event) {
            decisions.add(event);
        }
    }

    private static Container containerAt(GameTestHelper h, int x, int y, int z) {
        return ContainerAccess.at(h.getLevel(), h.absolutePos(new BlockPos(x, y, z)))
                .orElseThrow();
    }

    private static int countIn(Container container, Item item) {
        int total = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void getFoodCooksFirst(GameTestHelper h) {
        GameTestSupport.platformAt(h, 200, 16);
        h.setBlock(8, 200, 4, Blocks.FURNACE);
        h.setBlock(12, 200, 4, Blocks.CHEST);
        Container chest = containerAt(h, 12, 200, 4);
        chest.setItem(0, new ItemStack(Items.BREAD, 2));
        chest.setChanged();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 201, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, 200, 4))),
                "furnace should be directly visible");
        c.inventory().addItem(new ItemStack(Items.BEEF, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        FoodListener n = new FoodListener(c);
        c.executionCoordinator().setEventSink(n);
        c.executionCoordinator().start(new GetFoodTask(1), "get_food");
        h.succeedWhen(() -> {
            h.assertTrue(
                    n.status == TaskStatus.SUCCESS, "not finished: " + n.status + " " + n.summary + " " + n.events);
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_BEEF), 1, "cooked beef");
            h.assertValueEqual(countIn(chest, Items.BREAD), 2, "the bread must stay in the chest");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void getFoodFromChest(GameTestHelper h) {
        GameTestSupport.platformAt(h, 152, 16);
        h.setBlock(8, 152, 8, Blocks.CHEST);
        Container chest = containerAt(h, 8, 152, 8);
        chest.setItem(0, new ItemStack(Items.BREAD, 5));
        chest.setChanged();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 153, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, 152, 8))),
                "bread chest should be directly visible");
        FoodListener n = new FoodListener(c);
        c.executionCoordinator().setEventSink(n);
        c.executionCoordinator().start(new GetFoodTask(2), "get_food");
        h.succeedWhen(() -> {
            h.assertTrue(
                    n.status == TaskStatus.SUCCESS, "not finished: " + n.status + " " + n.summary + " " + n.events);
            h.assertValueEqual(c.inventory().countItem(Items.BREAD), 2, "bread taken");
            h.assertValueEqual(countIn(chest, Items.BREAD), 3, "bread left in the chest");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void getFoodBakesBread(GameTestHelper h) {
        GameTestSupport.platformAt(h, 56, 16);
        h.setBlock(7, 56, 4, Blocks.CRAFTING_TABLE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 57, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(7, 56, 4))),
                "crafting table should be directly visible");
        c.inventory().addItem(new ItemStack(Items.WHEAT, 3));
        FoodListener n = new FoodListener(c);
        c.executionCoordinator().setEventSink(n);
        c.executionCoordinator().start(new GetFoodTask(1), "get_food");
        h.succeedWhen(() -> {
            h.assertTrue(
                    n.status == TaskStatus.SUCCESS, "not finished: " + n.status + " " + n.summary + " " + n.events);
            h.assertValueEqual(c.inventory().countItem(Items.BREAD), 1, "baked bread");
            h.assertValueEqual(c.inventory().countItem(Items.WHEAT), 0, "wheat used up");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 3600)
    public void getFoodHuntsAndCooks(GameTestHelper h) {
        GameTestSupport.platformAt(h, 80, 16);
        // Walled: a hurt cow panics and would otherwise run off the platform and die in the fall.
        GameTestSupport.enclose(h, 80, 16, 4);
        h.setBlock(8, 80, 3, Blocks.FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 81, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, 80, 3))),
                "furnace should be directly visible");
        h.spawn(EntityTypes.COW, 6, 81, 6);
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        FoodListener n = new FoodListener(c);
        c.executionCoordinator().setEventSink(n);
        c.executionCoordinator().start(new GetFoodTask(1), "get_food");
        h.succeedWhen(() -> {
            h.assertTrue(
                    n.status == TaskStatus.SUCCESS, "not finished: " + n.status + " " + n.summary + " " + n.events);
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_BEEF), 1, "cooked beef from the cow");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 3600)
    public void getFoodLeavesCommittedIngredientsForAQueuedOrder(GameTestHelper h) {
        GameTestSupport.platformAt(h, 110, 16);
        h.setBlock(8, 110, 4, Blocks.FURNACE);
        h.setBlock(8, 110, 8, Blocks.CHEST);
        Container chest = containerAt(h, 8, 110, 8);
        chest.setItem(0, new ItemStack(Items.BREAD, 3));
        chest.setChanged();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 111, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, 110, 4))),
                "furnace should be directly visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, 110, 8))),
                "bread chest should be directly visible");
        c.inventory().addItem(new ItemStack(Items.BEEF, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        // A long wait keeps the queue busy, so the order stays pending with its materials committed.
        c.executionCoordinator()
                .enqueue(
                        new QueuedStep(
                                "wait",
                                new com.google.gson.JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of()),
                        ctx -> new dev.friendai.features.interaction.minecraft.task.WaitTask(6000));
        c.executionCoordinator()
                .enqueue(
                        new QueuedStep(
                                "obtain_item",
                                com.google.gson.JsonParser.parseString(
                                                "{\"item\":\"minecraft:cooked_beef\",\"count\":1}")
                                        .getAsJsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of()),
                        ctx -> new dev.friendai.features.interaction.minecraft.task.WaitTask(6000));
        FoodListener n = new FoodListener(c);
        c.executionCoordinator().setEventSink(n);
        c.executionCoordinator().start(new GetFoodTask(1), "get_food");
        h.succeedWhen(() -> {
            h.assertTrue(
                    n.status == TaskStatus.SUCCESS, "not finished: " + n.status + " " + n.summary + " " + n.events);
            h.assertValueEqual(c.inventory().countItem(Items.BREAD), 1, "bread taken from the chest instead");
            h.assertValueEqual(countIn(chest, Items.BREAD), 2, "the rest of the bread stays in the chest");
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_BEEF), 0, "the committed beef must not be cooked");
            h.assertValueEqual(c.inventory().countItem(Items.BEEF), 1, "the beef the queued order committed must stay");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void getFoodUsesCommittedStockWhenNothingElseExists(GameTestHelper h) {
        GameTestSupport.platformAt(h, 116, 16);
        h.setBlock(8, 116, 3, Blocks.FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 117, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, 116, 3))),
                "furnace should be directly visible");
        c.inventory().addItem(new ItemStack(Items.BEEF, 1));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        // A long wait keeps the queue busy, so the order stays pending with its materials committed.
        c.executionCoordinator()
                .enqueue(
                        new QueuedStep(
                                "wait",
                                new com.google.gson.JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of()),
                        ctx -> new dev.friendai.features.interaction.minecraft.task.WaitTask(6000));
        c.executionCoordinator()
                .enqueue(
                        new QueuedStep(
                                "obtain_item",
                                com.google.gson.JsonParser.parseString(
                                                "{\"item\":\"minecraft:cooked_beef\",\"count\":1}")
                                        .getAsJsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of()),
                        ctx -> new dev.friendai.features.interaction.minecraft.task.WaitTask(6000));
        FoodListener n = new FoodListener(c);
        c.executionCoordinator().setEventSink(n);
        c.executionCoordinator().start(new GetFoodTask(1), "get_food");
        h.succeedWhen(() -> {
            h.assertTrue(
                    n.status == TaskStatus.SUCCESS, "not finished: " + n.status + " " + n.summary + " " + n.events);
            h.assertValueEqual(c.inventory().countItem(Items.COOKED_BEEF), 1, "the companion still fed itself");
            h.assertTrue(
                    n.summary.contains("set aside for queued work"), "the override must be reported: " + n.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void getFoodNothing(GameTestHelper h) {
        GameTestSupport.platformAt(h, 26, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 27, 2);
        FoodListener n = new FoodListener(c);
        c.executionCoordinator().setEventSink(n);
        c.executionCoordinator().start(new GetFoodTask(1), "get_food");
        h.succeedWhen(() -> {
            h.assertTrue(n.status == TaskStatus.FAILED, "not failed: " + n.status + " " + n.summary);
            h.assertValueEqual(
                    n.summary,
                    "You (the companion) can't find any food here: no food in chests, no crops, no animals and no way to fish",
                    "summary");
            // The claim is auditable: one decision record names the radii the scans used.
            var decision = n.decisions.stream()
                    .filter(event ->
                            "food_nothing_available".equals(event.facts().get("reason")))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("no record of the food scans: " + n.events));
            h.assertTrue(
                    decision.facts().get("options").contains("chest=16")
                            && decision.facts().get("options").contains("hunting=24"),
                    "the scans name their radii: " + decision.facts());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void hungryNoticeNearOwner(GameTestHelper h) {
        GameTestSupport.platformAt(h, 176, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 7, 177, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 177, 2);
        c.setOwner(owner.getUUID());
        c.hunger().load(6, 0.0f, 0.0f);
        FoodListener n = new FoodListener(c);
        c.executionCoordinator().setEventSink(n);
        c.hungerWatcher().setAutoDelayTicks(40);
        h.runAfterDelay(100, () -> {
            long near = n.notices.stream()
                    .filter(text -> text.startsWith("You (the companion) are hungry (6/20) and have no food; ")
                            && text.endsWith("blocks away"))
                    .count();
            h.assertValueEqual(near, 1L, "notices " + n.notices);
            h.assertValueEqual(n.notices.size(), 1, "the stage notice must come once: " + n.notices);
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void autoQuestWhenStarving(GameTestHelper h) {
        GameTestSupport.platformAt(h, 128, 16);
        h.setBlock(8, 128, 8, Blocks.CHEST);
        Container chest = containerAt(h, 8, 128, 8);
        chest.setItem(0, new ItemStack(Items.BREAD, 4));
        chest.setChanged();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 129, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, 128, 8))),
                "bread chest should be directly visible");
        c.hunger().load(3, 0.0f, 0.0f);
        FoodListener n = new FoodListener(c);
        c.executionCoordinator().setEventSink(n);
        c.hungerWatcher().setAutoDelayTicks(40);
        h.succeedWhen(() -> {
            h.assertTrue(
                    n.notices.contains("You (the companion) are starving and are going to get food on your own"),
                    "notices " + n.notices);
            h.assertTrue(
                    n.notices.stream()
                            .anyMatch(text ->
                                    text.startsWith("You (the companion) are hungry (3/20) and have no food; ")),
                    "no starving notice: " + n.notices);
            h.assertTrue(
                    n.getFoodSuccesses == 1,
                    "the quest did not succeed: " + n.status + " " + n.summary + " " + n.events);
            h.assertValueEqual(n.breadAtFinish, 2, "bread in the inventory when the quest finished");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void autoQuestCoolDown(GameTestHelper h) {
        GameTestSupport.platformAt(h, 44, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 45, 2);
        c.hunger().load(3, 0.0f, 0.0f);
        FoodListener n = new FoodListener(c);
        c.executionCoordinator().setEventSink(n);
        c.hungerWatcher().setAutoDelayTicks(40);
        c.hungerWatcher().setCoolDownTicks(400);
        int[] failedAt = {-1};
        h.succeedWhen(() -> {
            if (failedAt[0] < 0) {
                if (n.getFoodRuns >= 1 && n.status == TaskStatus.FAILED) {
                    failedAt[0] = c.tickCount;
                }
                h.assertTrue(
                        failedAt[0] >= 0,
                        "waiting for the auto quest to fail: " + n.status + " " + n.summary + " " + n.events + " "
                                + n.notices);
            }
            h.assertTrue(c.tickCount - failedAt[0] >= 200, "waiting 200 ticks after the failure");
            h.assertValueEqual(n.getFoodRuns, 1, "get_food runs after the cool-down started: " + n.events);
            h.assertTrue(
                    c.executionCoordinator()
                            .current()
                            .map(task -> !task.type().equals("get_food"))
                            .orElse(true),
                    "a new get_food quest is running inside the cool-down");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void autoQuestNeedsStarvingStage(GameTestHelper h) {
        GameTestSupport.platformAt(h, 230, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 231, 2);
        c.hunger().load(3, 0.0f, 0.0f);
        FoodListener n = new FoodListener(c);
        c.executionCoordinator().setEventSink(n);
        c.hungerWatcher().setAutoDelayTicks(40);
        int[] fedAt = {-1};
        h.succeedWhen(() -> {
            if (fedAt[0] < 0) {
                if (n.notices.stream()
                        .anyMatch(
                                text -> text.startsWith("You (the companion) are hungry (3/20) and have no food; "))) {
                    // Food arrived and was eaten between two watcher samples, so no item is left to be seen.
                    c.hunger().load(5, 0.0f, 0.0f);
                    fedAt[0] = c.tickCount;
                }
                h.assertTrue(fedAt[0] >= 0, "waiting for the starving notice: " + n.notices);
            }
            h.assertTrue(c.tickCount - fedAt[0] >= 120, "waiting out the auto delay and a margin");
            h.assertValueEqual(n.getFoodRuns, 0, "get_food finished after food rose to stage 2: " + n.events);
            h.assertTrue(
                    n.events.stream().noneMatch(event -> event.startsWith("get_food:")),
                    "a get_food task started at food 5: " + n.events);
            h.assertTrue(
                    c.executionCoordinator()
                            .current()
                            .map(task -> !task.type().equals("get_food"))
                            .orElse(true),
                    "a get_food task is running at food 5");
            h.assertTrue(
                    !n.notices.contains("You (the companion) are starving and are going to get food on your own"),
                    "the auto quest notice came at food 5: " + n.notices);
        });
    }

    /** Walking over flat ground is free while sprinting pays vanilla 0.1 exhaustion per block. */
    @GameTest(structure = GameTestArenas.ARENA_24, maxTicks = 300)
    public void sprintingDrainsHungerAndWalkingDoesNot(GameTestHelper h) {
        int floor = 160;
        GameTestSupport.platformAt(h, floor, 20);
        CompanionEntity walker = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        CompanionEntity runner = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 5);
        walker.hunger().load(20, 0.0f, 0.0f);
        runner.hunger().load(20, 0.0f, 0.0f);
        walker.setPaceMode(PaceMode.WALK);
        runner.setPaceMode(PaceMode.RUN);
        double walkerStart = walker.getX();
        double runnerStart = runner.getX();
        walker.executionCoordinator().start(new GoToTask(h.absoluteVec(new Vec3(16.5, floor + 1, 2.5))), "go_to");
        runner.executionCoordinator().start(new GoToTask(h.absoluteVec(new Vec3(16.5, floor + 1, 5.5))), "go_to");
        h.succeedWhen(() -> {
            h.assertTrue(
                    walker.getX() - walkerStart >= 11.0, "the walker has not travelled far enough to prove the cost");
            h.assertTrue(
                    runner.getX() - runnerStart >= 11.0, "the runner has not travelled far enough to prove the cost");
            h.assertTrue(
                    walker.hunger().exhaustion() == 0.0f,
                    "walking cost " + walker.hunger().exhaustion() + " exhaustion");
            h.assertTrue(
                    runner.hunger().exhaustion() >= 1.0f,
                    "sprinting cost only " + runner.hunger().exhaustion() + " exhaustion");
            h.assertValueEqual(runner.hunger().food(), 20, "running this far must not eat a food point yet");
        });
    }

    /** Below seven food points the companion walks; once fed it runs again. */
    @GameTest(structure = GameTestArenas.ARENA_24, maxTicks = 300)
    public void lowFoodBlocksSprinting(GameTestHelper h) {
        int floor = 170;
        GameTestSupport.platformAt(h, floor, 20);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        c.hunger().load(6, 0.0f, 0.0f);
        c.setPaceMode(PaceMode.RUN);
        h.assertFalse(c.canSprint(), "food 6 must not allow sprinting");
        double start = c.getX();
        c.executionCoordinator().start(new GoToTask(h.absoluteVec(new Vec3(18.5, floor + 1, 2.5))), "go_to");
        boolean[] sprintedHungry = {false};
        boolean[] sprintedFed = {false};
        h.onEachTick(() -> {
            if (!c.isSprinting()) {
                return;
            }
            if (c.hunger().food() <= 6) {
                sprintedHungry[0] = true;
            } else {
                sprintedFed[0] = true;
            }
        });
        h.runAfterDelay(30, () -> {
            h.assertFalse(sprintedHungry[0], "sprinted at food 6");
            h.assertTrue(c.getX() - start > 2.0, "the companion barely moved while hungry");
            c.hunger().load(7, 0.0f, 0.0f);
            h.assertTrue(c.canSprint(), "food 7 must allow sprinting");
        });
        h.succeedWhen(() -> {
            h.assertFalse(sprintedHungry[0], "sprinted at food 6");
            h.assertTrue(sprintedFed[0], "never sprinted after reaching food 7");
        });
    }

    /** Swimming costs vanilla 0.01 a metre, a tenth of the sprinting rate: water travel must not be free. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void swimmingSpendsHunger(GameTestHelper h) {
        int floor = 270;
        GameTestSupport.platformAt(h, floor, 14);
        for (int x = 5; x <= 10; x++) {
            for (int z = 1; z <= 5; z++) {
                h.setBlock(new BlockPos(x, floor + 1, z), Blocks.WATER);
                h.setBlock(new BlockPos(x, floor + 2, z), Blocks.WATER);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        c.setPaceMode(PaceMode.WALK);
        c.hunger().load(20, 5.0f, 0.0f);
        Vec3 target = h.absoluteVec(new Vec3(11.5, floor + 1, 3.5));
        c.executionCoordinator().start(new GoToTask(target), "go_to");
        h.succeedWhen(() -> {
            h.assertTrue(c.position().distanceTo(target) < 1.5, "did not cross the pool: " + c.position());
            float spent = c.hunger().exhaustion();
            h.assertTrue(spent > 0.02f, "swimming spent only " + spent + " of exhaustion");
            h.assertTrue(spent < 0.2f, "swimming cost like sprinting: " + spent);
        });
    }

    /** A sprinting jump costs vanilla 0.2 exhaustion, a standing jump 0.05. */
    @GameTest
    public void sprintJumpCostsMoreHunger(GameTestHelper h) {
        GameTestSupport.platformAt(h, 210, 8);
        CompanionEntity jockey = h.spawn(FriendaiEntities.COMPANION, 2, 211, 2);
        CompanionEntity stander = h.spawn(FriendaiEntities.COMPANION, 4, 211, 4);
        jockey.hunger().load(20, 0.0f, 0.0f);
        stander.hunger().load(20, 0.0f, 0.0f);
        jockey.setSprinting(true);
        jockey.jumpFromGround();
        stander.jumpFromGround();
        h.assertTrue(
                Math.abs(jockey.hunger().exhaustion() - 0.2f) < 1e-4f,
                "a sprinting jump cost " + jockey.hunger().exhaustion());
        h.assertTrue(
                Math.abs(stander.hunger().exhaustion() - 0.05f) < 1e-4f,
                "a standing jump cost " + stander.hunger().exhaustion());
        h.succeed();
    }
}
