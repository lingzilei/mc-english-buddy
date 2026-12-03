package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.agent.verify.OutcomeChecker;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.queue.QueueSave;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.queue.RetryPolicy;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.server.agent.OutcomeFacts;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.queue.CompanionGuardFacts;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;

/** End-to-end queue tool validation on the server. */
public final class QueueTests {
    private static final class ThrowOnStartTask implements Task {
        @Override
        public String type() {
            return "throw_on_restore_start";
        }

        @Override
        public void start(TaskContext context) {
            throw new IllegalStateException("restore start failed");
        }

        @Override
        public TaskStatus tick(TaskContext context) {
            return TaskStatus.RUNNING;
        }

        @Override
        public void stop(TaskContext context) {}

        @Override
        public String describe() {
            return "throwing restore task";
        }

        @Override
        public String resultSummary() {
            return "unexpected completion";
        }
    }

    /** A task that dies after its tool may already have committed part of its work. */
    private static final class CrashOnTickTask implements Task {
        @Override
        public String type() {
            return "move_items";
        }

        @Override
        public void start(TaskContext context) {}

        @Override
        public TaskStatus tick(TaskContext context) {
            throw new IllegalStateException("crashed before it recorded where it stopped");
        }

        @Override
        public void stop(TaskContext context) {}

        @Override
        public String describe() {
            return "transfer";
        }

        @Override
        public String resultSummary() {
            return "unexpected completion";
        }
    }

    /** Ends at once with a measured remainder, the shape a delivery that ran short reports. */
    private static final class PartialWorkTask implements Task {
        @Override
        public String type() {
            return "partial_work";
        }

        @Override
        public void start(TaskContext context) {}

        @Override
        public TaskStatus tick(TaskContext context) {
            return TaskStatus.FAILED;
        }

        @Override
        public void stop(TaskContext context) {}

        @Override
        public String describe() {
            return "partial handover";
        }

        @Override
        public String resultSummary() {
            return "handed over 3 of 8 wheat";
        }

        @Override
        public Optional<TaskWorkResult> workResult() {
            return Optional.of(new TaskWorkResult(
                    List.of(new TaskWorkResult.Line("minecraft:wheat", 8, 3, TaskWorkResult.Evidence.HANDED_OVER)),
                    "short_stock",
                    "",
                    "hand over the remaining wheat"));
        }
    }

    /** Records what the coordinator tells the brain, so a stop can be told apart from a finish. */
    private static final class RecordingSink implements TaskEventSink {
        final List<String> finished = new ArrayList<>();
        final List<String> cancelled = new ArrayList<>();

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            finished.add(toolName + ":" + status);
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            cancelled.add(toolName + ":" + reason);
        }
    }

    /**
     * The seam BrainServiceTests uses to count turns: every request is recorded and answered without a model, so a
     * status read that wrongly posted a brain event would show up here as a request.
     */
    private static final class CountingGateway implements LlmGateway {
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        }
    }

    private static QueuedStep stayStep(UUID principal) {
        return new QueuedStep(
                "stay",
                new JsonObject(),
                null,
                List.of(),
                GuardAction.WAIT,
                FailurePolicy.ASK,
                1,
                List.of(),
                principal,
                false);
    }

    @GameTest(maxTicks = 200)
    public void queueEditPauseStopsTheRunningStepAndResumeContinuesIt(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller ownerCaller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        var coordinator = companion.executionCoordinator();
        int[] ticks = {0};
        long plan = coordinator.enqueuePlan(
                "held through the tool",
                List.of(new QueuedStep(
                        "stay", new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of())),
                List.of(context -> new Task() {
                    @Override
                    public String type() {
                        return "stay";
                    }

                    @Override
                    public void start(TaskContext context) {}

                    @Override
                    public TaskStatus tick(TaskContext context) {
                        ticks[0]++;
                        return TaskStatus.RUNNING;
                    }

                    @Override
                    public void stop(TaskContext context) {}

                    @Override
                    public String describe() {
                        return "stay";
                    }

                    @Override
                    public String resultSummary() {
                        return "";
                    }
                }),
                PlanOptions.DEFAULT);
        long job = coordinator.queue().jobsOfPlan(plan).getFirst().id();
        coordinator.tick();
        h.assertTrue(coordinator.runningJobIs(job), "the queued step starts");
        int before = ticks[0];

        ToolResult paused = run(tools, "queue_edit", "{\"action\":\"pause\",\"plan\":" + plan + "}", ownerCaller);
        h.assertTrue(!paused.error(), "pause failed: " + paused.content());
        h.assertTrue(
                paused.content().contains("stops at its next tick"),
                "the acknowledgement names the boundary: " + paused.content());
        coordinator.tick();
        coordinator.tick();
        h.assertValueEqual(ticks[0], before, "no further work happens under the pause");

        ToolResult resumed = run(tools, "queue_edit", "{\"action\":\"resume\",\"plan\":" + plan + "}", ownerCaller);
        h.assertTrue(!resumed.error(), "resume failed: " + resumed.content());
        for (int i = 0; i < 4 && ticks[0] == before; i++) coordinator.tick();
        h.assertTrue(ticks[0] > before, "resuming continues the same step");
        coordinator.stop("test over");
        h.succeed();
    }

    private static ToolResult run(ToolExecutor tools, String name, String json) {
        JsonObject args = JsonParser.parseString(json).getAsJsonObject();
        return tools.execute(new ToolCall("queue-test", name, args, json, null));
    }

    private static ToolResult run(ToolExecutor tools, String name, String json, Caller caller) {
        JsonObject args = JsonParser.parseString(json).getAsJsonObject();
        return tools.execute(new ToolCall("queue-test", name, args, json, null), caller);
    }

    @GameTest
    public void aDeliveryPlanWithoutRepairConsentDoesNotQueueAcquisition(GameTestHelper h) {
        var fixture = deliveryFixture(h);
        queueDiamondDelivery(h, fixture, false);
        h.assertValueEqual(fixture.runner().idleRepairInserted(), 0, "auto_repair=false must prevent acquisition");
        h.assertTrue(
                fixture.runner().queue().jobs().stream()
                        .noneMatch(job -> job.tool().equals("obtain_item")),
                "no acquisition may enter the queue");
        h.succeed();
    }

    @GameTest
    public void aShortDeliveryWithoutADeathHandsOverTheFiveCarriedItems(GameTestHelper h) {
        var fixture = deliveryFixture(h);
        fixture.companion().inventory().addItem(new ItemStack(Items.DIAMOND, 5));
        var result = run(fixture.tools(), "queue_add", """
                {"priority":1,"auto_repair":true,"steps":[{"tool":"give_items",
                  "args":"{\\"item\\":\\"minecraft:diamond\\",\\"count\\":64,\\"strict\\":false}"}]}
                """, fixture.caller());
        h.assertFalse(result.error(), "delivery was refused: " + result.content());
        fixture.runner().resume();
        fixture.runner().tick();
        h.assertValueEqual(fixture.runner().idleRepairInserted(), 0, "no death means no acquisition");

        h.succeedWhen(() -> {
            fixture.runner().tick();
            for (var delivery : fixture.companion().delivered().entries()) {
                if (!(h.getLevel().getEntity(delivery.drop())
                                instanceof net.minecraft.world.entity.item.ItemEntity drop)
                        || drop.hasPickUpDelay()) continue;
                fixture.owner().snapTo(drop.getX(), drop.getY(), drop.getZ(), 0, 0);
                drop.playerTouch(fixture.owner());
            }
            h.assertValueEqual(fixture.owner().getInventory().countItem(Items.DIAMOND), 5, "all five arrive");
            h.assertValueEqual(
                    fixture.runner().idleRepairInserted(), 0, "the short delivery did not queue acquisition");
        });
    }

    @GameTest
    public void aShortDeliveryPreservesTheReserveAndHandsOverThePartialShare(GameTestHelper h) {
        var fixture = deliveryFixture(h);
        fixture.companion().inventory().addItem(new ItemStack(Items.DIAMOND, 2));
        queueDiamondDelivery(h, fixture, true);
        h.assertValueEqual(fixture.runner().idleRepairInserted(), 0, "no acquisition was queued");

        h.succeedWhen(() -> {
            fixture.runner().tick();
            for (var delivery : fixture.companion().delivered().entries()) {
                if (!(h.getLevel().getEntity(delivery.drop())
                                instanceof net.minecraft.world.entity.item.ItemEntity drop)
                        || drop.hasPickUpDelay()) continue;
                fixture.owner().snapTo(drop.getX(), drop.getY(), drop.getZ(), 0, 0);
                drop.playerTouch(fixture.owner());
            }
            h.assertValueEqual(fixture.runner().idleRepairInserted(), 0, "short deliveries do not start acquisition");
            h.assertValueEqual(
                    fixture.owner().getInventory().countItem(Items.DIAMOND), 1, "the available share arrives");
            h.assertValueEqual(fixture.companion().inventory().countItem(Items.DIAMOND), 1, "the reserve stays");
        });
    }

    @GameTest
    public void aDeliveryWithoutDeathLeavesMatchingDropsBehindAWall(GameTestHelper h) {
        var fixture = deliveryFixture(h);
        fixture.companion().inventory().addItem(new ItemStack(Items.DIAMOND, 1));
        h.setBlock(3, 2, 2, net.minecraft.world.level.block.Blocks.STONE);
        h.setBlock(3, 3, 2, net.minecraft.world.level.block.Blocks.STONE);
        var at = h.absoluteVec(new net.minecraft.world.phys.Vec3(4.5, 2, 2.5));
        var ground = new net.minecraft.world.entity.item.ItemEntity(
                h.getLevel(), at.x, at.y, at.z, new ItemStack(Items.DIAMOND, 4));
        h.getLevel().addFreshEntity(ground);
        queueDiamondDelivery(h, fixture, true);
        h.runAfterDelay(10, () -> {
            h.assertValueEqual(fixture.runner().idleRepairInserted(), 0, "no death means no acquisition");
            h.assertFalse(ground.isRemoved(), "the drop remains behind the wall");
            h.assertValueEqual(ground.getItem().getCount(), 4, "a delivery cannot take unowned stock");
            h.succeed();
        });
    }

    @GameTest
    public void aMatchingQueuedAcquisitionPreventsADuplicateDeliveryRepair(GameTestHelper h) {
        aMatchingQueuedAcquisitionPreventsADuplicateDeliveryRepair(
                h, "obtain_item", "{\"item\":\"minecraft:diamond\",\"count\":3}");
    }

    @GameTest
    public void aMatchingQueuedBatchAcquisitionPreventsADuplicateDeliveryRepair(GameTestHelper h) {
        aMatchingQueuedAcquisitionPreventsADuplicateDeliveryRepair(
                h, "obtain_items", "{\"items\":[{\"item\":\"minecraft:diamond\",\"count\":3}]}");
    }

    @GameTest
    public void eightWaitingDeliveriesLetTheirLowerPriorityAcquisitionStart(GameTestHelper h) {
        var fixture = deliveryFixture(h);
        var runner = fixture.runner();
        var acquisition = new JsonObject();
        acquisition.addProperty("item", "minecraft:diamond");
        acquisition.addProperty("count", 8);
        runner.enqueue(
                new QueuedStep(
                        "obtain_item",
                        acquisition,
                        0,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        fixture.owner().getUUID(),
                        false),
                context -> new StayTask());
        long acquisitionId = runner.queue().jobs().getFirst().id();

        var deliveries = new com.google.gson.JsonArray();
        for (int i = 0; i < 8; i++) {
            var step = new JsonObject();
            step.addProperty("tool", "give_items");
            step.addProperty("args", "{\"item\":\"minecraft:diamond\",\"count\":1,\"strict\":true}");
            deliveries.add(step);
        }
        var plan = new JsonObject();
        plan.addProperty("priority", 10);
        plan.addProperty("auto_repair", true);
        plan.addProperty("optimize", true);
        plan.add("steps", deliveries);
        var queued = run(fixture.tools(), "queue_add", plan.toString(), fixture.caller());
        h.assertFalse(queued.error(), queued.content());
        var jobs = runner.queue().jobs().stream()
                .filter(job -> job.tool().equals("give_items"))
                .toList();
        h.assertValueEqual(jobs.size(), 8, "all eight deliveries remain in the flat queue");
        h.assertTrue(jobs.stream().allMatch(job -> job.after().isEmpty()), "each delivery is independently ready");
        runner.restoreDeliveryDeathCarry(runner.captureDeliveryDeathCarry(java.util.Set.of("minecraft:diamond")));
        runner.resume();
        runner.tick();

        h.assertTrue(
                runner.runningJobIs(acquisitionId), "the existing acquisition starts behind eight waiting deliveries");
        h.assertValueEqual(runner.idleRepairInserted(), 0, "no duplicate acquisition was inserted");
        h.succeed();
    }

    @GameTest
    public void aReplacementStepDoesNotWaitOnTheOldDeliveriesAcquisition(GameTestHelper h) {
        var fixture = deliveryFixture(h);
        var runner = fixture.runner();
        runner.setRepairFactory((principal, args) ->
                Optional.of(new ExecutionCoordinator.RepairPlan(context -> new StayTask(), false)));
        var queued = run(fixture.tools(), "queue_add", """
                {"auto_repair":true,"optimize":true,"steps":[
                  {"tool":"give_items","args":"{\\"item\\":\\"minecraft:diamond\\",\\"count\\":2,\\"strict\\":true}"}]}
                """, fixture.caller());
        h.assertFalse(queued.error(), queued.content());
        long delivery = runner.queue().jobs().getFirst().id();
        runner.restoreDeliveryDeathCarry(runner.captureDeliveryDeathCarry(java.util.Set.of("minecraft:diamond")));
        runner.resume();
        runner.tick();
        long remedy = runner.queue().job(delivery).orElseThrow().after().getFirst();
        h.assertTrue(runner.runningJobIs(remedy), "the old delivery has started its own acquisition");

        var replace = new JsonObject();
        replace.addProperty("action", "replace");
        replace.addProperty("job", delivery);
        replace.add("steps", JsonParser.parseString("[{\"tool\":\"wait\",\"args\":\"{\\\"seconds\\\":1}\"}]"));
        var edited = run(fixture.tools(), "queue_edit", replace.toString(), fixture.caller());
        h.assertFalse(edited.error(), edited.content());
        var replacement = runner.queue().jobs().stream()
                .filter(job -> job.tool().equals("wait"))
                .findFirst()
                .orElseThrow();
        runner.tick();

        h.assertTrue(
                runner.runningJobIs(replacement.id()), "the replacement runs after the obsolete acquisition stops");
        h.assertFalse(runner.runningJobIs(remedy), "the old acquisition no longer owns the body");
        h.succeed();
    }

    private static void aMatchingQueuedAcquisitionPreventsADuplicateDeliveryRepair(
            GameTestHelper h, String tool, String args) {
        var fixture = deliveryFixture(h);
        var step = new JsonObject();
        step.addProperty("tool", tool);
        step.addProperty("args", args);
        var steps = new com.google.gson.JsonArray();
        steps.add(step);
        var plan = new JsonObject();
        plan.addProperty("optimize", true);
        plan.add("steps", steps);
        var result = run(fixture.tools(), "queue_add", plan.toString(), fixture.caller());
        h.assertFalse(result.error(), "the existing acquisition was refused: " + result.content());
        var jobs = fixture.runner().queue().jobs();
        h.assertValueEqual(jobs.size(), 1, "the flat acquisition plan must already have a pending job");
        h.assertValueEqual(jobs.getFirst().tool(), tool, "the planned acquisition is in the queue");
        var queue = fixture.runner().queue();
        queue.setHold(
                dev.friendai.execution.queue.HoldKey.job(jobs.getFirst().id()),
                dev.friendai.execution.queue.QueueHold.pause("owner"));
        queueDiamondDelivery(h, fixture, true, false, true);
        h.assertValueEqual(fixture.runner().idleRepairInserted(), 0, "the pending acquisition has the same target");
        var delivery = queue.jobs().stream()
                .filter(job -> job.tool().equals("give_items"))
                .findFirst()
                .orElseThrow();
        h.assertValueEqual(delivery.state(), JobState.PENDING, "the delivery waits for the held acquisition");
        h.assertValueEqual(
                fixture.runner().queue().job(jobs.getFirst().id()).orElseThrow().state(),
                JobState.PENDING,
                "the pending acquisition is kept");
        h.succeed();
    }

    private record DeliveryFixture(CompanionEntity companion, ServerPlayer owner, ToolExecutor tools, Caller caller) {
        ExecutionCoordinator runner() {
            return companion.executionCoordinator();
        }
    }

    private static DeliveryFixture deliveryFixture(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        var companion = CompanionManager.get(server).summon(owner);
        companion.executionCoordinator().suspend();
        // The ordinary queue and delivery run in the world. Acquisition is made deterministically unavailable.
        companion
                .executionCoordinator()
                .setRepairFactory((principal, args) ->
                        Optional.of(new ExecutionCoordinator.RepairPlan(context -> new ThrowOnStartTask(), false)));
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        return new DeliveryFixture(companion, owner, tools, new Caller(owner.getUUID(), "Owner", AccessLevel.OWNER));
    }

    private static void queueDiamondDelivery(GameTestHelper h, DeliveryFixture fixture, boolean autoRepair) {
        queueDiamondDelivery(h, fixture, autoRepair, false, false);
    }

    private static void queueDiamondDelivery(
            GameTestHelper h, DeliveryFixture fixture, boolean autoRepair, boolean strict, boolean death) {
        var args = new JsonObject();
        args.addProperty("item", "minecraft:diamond");
        args.addProperty("count", 2);
        args.addProperty("retain", 1);
        args.addProperty("strict", strict);
        var step = new JsonObject();
        step.addProperty("tool", "give_items");
        step.addProperty("args", args.toString());
        var steps = new com.google.gson.JsonArray();
        steps.add(step);
        var plan = new JsonObject();
        plan.addProperty("priority", 1);
        plan.addProperty("auto_repair", autoRepair);
        plan.add("steps", steps);
        var result = run(fixture.tools(), "queue_add", plan.toString(), fixture.caller());
        h.assertFalse(result.error(), "delivery was refused: " + result.content());
        if (death)
            fixture.runner()
                    .restoreDeliveryDeathCarry(
                            fixture.runner().captureDeliveryDeathCarry(java.util.Set.of("minecraft:diamond")));
        fixture.runner().resume();
        fixture.runner().tick();
    }

    @GameTest
    public void aFullQueueAsksBeforeStartingAStrictDeliveryAfterDeath(GameTestHelper h) {
        var fixture = deliveryFixture(h);
        fixture.companion().inventory().addItem(new ItemStack(Items.DIAMOND, 2));
        var queue = fixture.runner().queue();
        for (int i = 1; i < queue.limits().maxJobs(); i++) {
            fixture.runner()
                    .enqueue(
                            new QueuedStep(
                                    "wait",
                                    new JsonObject(),
                                    0,
                                    List.of(),
                                    GuardAction.WAIT,
                                    null,
                                    1,
                                    List.of(),
                                    fixture.owner().getUUID(),
                                    false),
                            context -> new dev.friendai.features.interaction.minecraft.task.WaitTask(120));
        }
        queueDiamondDelivery(h, fixture, true, true, true);
        var delivery = queue.jobs().stream()
                .filter(job -> job.tool().equals("give_items"))
                .findFirst()
                .orElseThrow();
        h.assertValueEqual(
                queue.planStatus(delivery.planId()),
                PlanStatus.NEEDS_DECISION,
                "a refused strict acquisition needs an owner decision before the delivery runs");
        h.assertTrue(fixture.companion().delivered().entries().isEmpty(), "nothing was handed over");
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void optimizedJobsExecuteTheMergedArgumentsAsTheOriginalPrincipal(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller ownerCaller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        Caller optimizer = new Caller(UUID.randomUUID(), "helper", AccessLevel.TRUSTED);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        var coordinator = companion.executionCoordinator();
        coordinator.suspend();
        ToolResult added = run(
                tools,
                "queue_add",
                "{\"steps\":["
                        + "{\"tool\":\"mine_blocks\",\"args\":\"{\\\"block\\\":\\\"minecraft:coal_ore\\\",\\\"count\\\":2}\"},"
                        + "{\"tool\":\"mine_blocks\",\"args\":\"{\\\"block\\\":\\\"minecraft:iron_ore\\\",\\\"count\\\":3}\"}],"
                        + "\"optimize\":true}",
                ownerCaller);
        h.assertTrue(!added.error(), "queue_add failed: " + added.content());
        var queue = companion.executionCoordinator().queue();
        var plan = queue.plans().getFirst();
        var jobs = queue.jobsOfPlan(plan.id());
        h.assertTrue(jobs.size() == 2, "the differing block keeps both jobs pending");
        long second = jobs.get(1).id();
        ToolResult updated = run(
                tools,
                "queue_edit",
                "{\"action\":\"update\",\"job\":" + second
                        + ",\"args\":\"{\\\"block\\\":\\\"minecraft:coal_ore\\\",\\\"count\\\":3}\"}",
                ownerCaller);
        h.assertTrue(!updated.error(), "update failed: " + updated.content());
        ToolResult optimized =
                run(tools, "queue_edit", "{\"action\":\"optimize\",\"plan\":" + plan.id() + "}", optimizer);
        h.assertTrue(!optimized.error(), "optimize failed: " + optimized.content());
        h.assertTrue(optimized.content().contains("count=5"), "the jobs should merge: " + optimized.content());
        coordinator.resume();
        String[] started = {null};
        boolean[] principalKept = {false};
        h.succeedWhen(() -> {
            coordinator.tick();
            if (started[0] == null) {
                var task = coordinator.current().orElse(null);
                if (task == null || !task.describe().startsWith("mining")) return;
                started[0] = task.describe();
                principalKept[0] =
                        owner.equals(coordinator.activeJob().orElseThrow().principal());
            }
            h.assertTrue(started[0].contains("mining 5"), "execution must use the merged count, got: " + started[0]);
            h.assertTrue(principalKept[0], "the optimized job keeps its original principal");
        });
    }

    @GameTest
    public void queueAddRejectsBadStepsWithoutAdding(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        ToolResult badDependency = run(
                tools,
                "queue_add",
                "{\"steps\":[{\"tool\":\"drop_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:dirt\\\",\\\"count\\\":1}\",\"after\":[1]}]}");
        h.assertTrue(badDependency.error(), "forward dependency should fail: " + badDependency.content());
        h.assertTrue(
                companion.executionCoordinator().queue().jobCount() == 0
                        && companion.executionCoordinator().queue().planCount() == 0,
                "invalid input partially changed the queue");
        h.succeed();
    }

    /**
     * "If you have a pickaxe, mine stone" with no else, queued for a companion with no pickaxe: the plan would finish
     * at once and report success with nothing done. A live player request was swallowed exactly this way.
     */
    @GameTest
    public void queueAddRefusesAPlanWhoseConditionsSkipEveryStep(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller caller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        String idle = "{\"goal\":\"get stone\",\"steps\":[{\"when\":{\"type\":\"has_item\",\"item\":"
                + "\"minecraft:wooden_pickaxe\"},\"then\":[{\"tool\":\"jump\"}]}]}";
        ToolResult refused = run(tools, "queue_add", idle, caller);
        h.assertTrue(
                refused.error() && refused.content().contains("without doing anything"),
                "a plan that runs no step must be refused: " + refused.content());
        h.assertValueEqual(companion.executionCoordinator().queue().planCount(), 0, "nothing was queued");

        companion.inventory().addItem(new ItemStack(Items.WOODEN_PICKAXE));
        ToolResult queued = run(tools, "queue_add", idle, caller);
        h.assertTrue(!queued.error(), "the same plan runs once its condition holds: " + queued.content());
        h.succeed();
    }

    /**
     * The same order admitted by the planner is refused by the tool: a plan that does not deliver what the owner asked
     * for never starts, and the refusal names the missing delivery.
     */
    @GameTest
    public void queueAddRefusesAPartialOwnerDelivery(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller caller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        String partial = "{\"goal\":\"give me 4 cobblestone\",\"steps\":["
                + "{\"tool\":\"give_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:cobblestone\\\",\\\"count\\\":2}\"}]}";
        ToolResult refused = run(tools, "queue_add", partial, caller);
        h.assertTrue(
                refused.error() && refused.content().contains("does not cover the order"),
                "a partial delivery must not start: " + refused.content());
        h.assertTrue(
                refused.content().contains("owner 4"), "the refusal names the missing quantity: " + refused.content());
        h.assertValueEqual(companion.executionCoordinator().queue().planCount(), 0, "nothing was queued");

        String whole = "{\"goal\":\"give me 4 cobblestone\",\"steps\":["
                + "{\"tool\":\"give_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:cobblestone\\\",\\\"count\\\":4}\"}]}";
        ToolResult queued = run(tools, "queue_add", whole, caller);
        h.assertTrue(!queued.error(), "the full delivery is admitted: " + queued.content());
        h.succeed();
    }

    @GameTest
    public void queueShowIncludesPlanAndJobs(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        Caller caller = new Caller(owner, "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);
        ToolResult added = run(
                tools,
                "queue_add",
                "{\"goal\":\"drop dirt\",\"steps\":[{\"tool\":\"drop_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:dirt\\\",\\\"count\\\":1}\"}]}",
                caller);
        h.assertTrue(!added.error(), "queue_add failed: " + added.content());
        ToolResult shown = run(tools, "queue_show", "{}", caller);
        h.assertTrue(
                !shown.error()
                        && shown.content().contains("drop dirt")
                        && shown.content().contains("drop_items"),
                "queue_show did not include the added plan: " + shown.content());
        h.succeed();
    }

    @GameTest
    public void activeQueueJobSurvivesEntitySave(GameTestHelper h) {
        CompanionEntity original = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        original.setOwner(owner);
        original.executionCoordinator()
                .enqueue(
                        new QueuedStep(
                                "stay",
                                new JsonObject(),
                                null,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of(),
                                owner,
                                false),
                        ctx -> new StayTask());
        TagValueOutput output = TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        original.saveWithoutId(output);
        CompanionEntity restored = h.spawn(FriendaiEntities.COMPANION, 5, 2, 5);
        restored.load(
                TagValueInput.create(ProblemReporter.DISCARDING, h.getLevel().registryAccess(), output.buildResult()));
        h.assertTrue(restored.executionCoordinator().queue().jobCount() == 1, "queued job did not restore");
        h.assertTrue(
                restored.executionCoordinator().queue().jobs().getFirst().state()
                        == dev.friendai.execution.queue.JobState.RUNNING,
                "active job state did not restore");
        h.assertTrue(
                restored.executionCoordinator().suspended(), "restored owner work waits while the owner is offline");
        h.assertTrue(
                restored.executionCoordinator().current().isEmpty(),
                "restored owner work must not start before the owner logs in");
        long jobId = restored.executionCoordinator().queue().jobs().getFirst().id();
        h.assertTrue(
                restored.executionCoordinator().persistenceActiveJobId() == jobId,
                "the deferred task is still the active work of its job for persistence");
        h.assertTrue(
                restored.executionCoordinator().persistenceTaskState().isPresent(),
                "the deferred checkpoint must survive a save");
        TagValueOutput secondOutput = TagValueOutput.createWithContext(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess());
        restored.saveWithoutId(secondOutput);
        CompanionEntity again = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        again.load(TagValueInput.create(
                ProblemReporter.DISCARDING, h.getLevel().registryAccess(), secondOutput.buildResult()));
        h.assertTrue(
                again.executionCoordinator().queue().jobCount() == 1,
                "a save while the owner is away must keep the restored queue");
        h.assertTrue(
                again.executionCoordinator().queue().jobs().getFirst().state()
                        == dev.friendai.execution.queue.JobState.RUNNING,
                "the deferred job stays running across the save");
        h.assertTrue(again.executionCoordinator().suspended(), "the second restore also waits for the owner");
        CompanionManager.get(h.getLevel().getServer()).register(again);
        GameTestSupport.runtime(h.getLevel().getServer()).sessions().onOwnerJoined(owner);
        h.assertTrue(
                again.executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("stay"))
                        .orElse(false),
                "the restored task starts when the owner joins");
        h.succeed();
    }

    @GameTest
    public void restoredAskPlanWaitsAfterTaskStartFailure(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ExecutionCoordinator execution = new ExecutionCoordinator(companion, () -> 32, () -> true);
        JobQueue queue = new JobQueue(companion.serverSettings().queueLimits());
        JobQueue.Added plan = queue.addPlan(
                "restored decision",
                List.of(new QueuedStep(
                        "throw_on_restore_start",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of())),
                new PlanOptions(0, FailurePolicy.ASK, 0));
        long jobId = plan.jobIds().getFirst();
        queue.markRunning(jobId);

        execution.installRestoredState(new QueueSave.Decoded(queue, jobId), Map.of(), Map.of(), new ThrowOnStartTask());
        execution.tick();

        Job failed = execution.queue().job(jobId).orElseThrow();
        h.assertTrue(failed.state() == JobState.FAILED, "failed restored task should stay failed");
        h.assertTrue(
                execution.queue().planStatus(plan.planId()) == PlanStatus.NEEDS_DECISION,
                "failed ASK plan should still require a decision");
        h.assertTrue(execution.current().isEmpty(), "default follow must wait for the owner's decision");
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void theOutcomeSnapshotReadsHealthAndFoodOffTheBody(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.setHealth(companion.getMaxHealth() * 0.5f);

        var snapshot = dev.friendai.server.agent.OutcomeFacts.snapshot(companion);
        h.assertValueEqual(snapshot.healthPercent(), 50, "the snapshot carries the body's health");
        h.assertTrue(snapshot.foodLevel() >= 0, "and its hunger: " + snapshot.foodLevel());
        h.succeed();
    }

    @GameTest(maxTicks = 300)
    public void theLastDirectJobCanBeRetriedAfterItStops(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        coordinator.enqueue(
                new QueuedStep(
                        "stay",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new StayTask());
        for (int i = 0; i < 5; i++) {
            coordinator.tick();
        }
        coordinator.stop("test");
        coordinator.tick();
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the stopped job is gone");
        h.assertFalse(coordinator.retryLast() == false, "the last direct job can be retried");
        h.assertValueEqual(coordinator.queue().jobCount(), 1, "retry queues exactly one job again");
        h.assertValueEqual(coordinator.queue().jobs().getFirst().tool(), "stay", "retry keeps the same tool");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aTaskThatFinishesFarFromTheOwnerStillReportsTheOwnerDistanceDelta(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        // A live owner, because the distance fact is read through the player list.
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "far", 2, 2, 2, true).player();
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        RecordingSink events = new RecordingSink();
        coordinator.setEventSink(events);

        var before = OutcomeFacts.snapshot(companion);
        h.assertTrue(before.ownerDistance() >= 0, "the online owner must have a distance: " + before.ownerDistance());

        // The owner walks ~20 blocks away while the companion stays put, and the queued stay still ends by itself.
        Vec3 far = h.absoluteVec(new Vec3(15, 2, 15));
        owner.teleportTo(far.x, far.y, far.z);
        coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(40));
        for (int i = 0; i < 80 && coordinator.queue().jobCount() > 0; i++) coordinator.tick();
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the short stay finishes on its own");
        h.assertTrue(events.finished.contains("stay:SUCCESS"), "the finish is reported: " + events.finished);

        var after = OutcomeFacts.snapshot(companion);
        h.assertTrue(
                after.ownerDistance() - before.ownerDistance() >= 8,
                "the owner is far away by the end: " + before.ownerDistance() + " -> " + after.ownerDistance());
        var outcome = OutcomeChecker.check(before, after, true, List.of(), new CompanionGuardFacts(companion));
        h.assertTrue(
                outcome.factsLine().contains("owner " + after.ownerDistance() + " blocks away"),
                "the finished task reports the owner distance: " + outcome.factsLine());
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void anOwnerStopDoesNotProduceATaskFinishedEvent(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        RecordingSink events = new RecordingSink();
        coordinator.setEventSink(events);
        coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(200));
        for (int i = 0; i < 5; i++) coordinator.tick();
        h.assertTrue(coordinator.current().isPresent(), "the queued stay runs before the stop");
        h.assertTrue(events.finished.isEmpty(), "nothing finished before the stop: " + events.finished);

        coordinator.stop("owner asked");
        coordinator.tick();

        h.assertTrue(events.finished.isEmpty(), "an owner stop is a cancellation, not a finish: " + events.finished);
        h.assertTrue(
                events.cancelled.contains("stay:owner asked"),
                "the stop reaches the brain as a cancellation: " + events.cancelled);
        h.succeed();
    }

    @GameTest(maxTicks = 300)
    public void aCancelledQueuedJobCanBeRetriedAndRunsToCompletion(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        RecordingSink events = new RecordingSink();
        coordinator.setEventSink(events);
        coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(15));
        for (int i = 0; i < 4; i++) coordinator.tick();
        coordinator.stop("owner asked");
        coordinator.tick();
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the stopped job is gone");

        h.assertTrue(coordinator.retryLast(), "a cancelled direct job can be retried");
        h.assertValueEqual(coordinator.queue().jobCount(), 1, "retry queues the job again");
        h.assertValueEqual(coordinator.queue().jobs().getFirst().tool(), "stay", "the retried job is the same tool");
        long retried = coordinator.queue().jobs().getFirst().id();

        for (int i = 0; i < 80 && coordinator.queue().job(retried).isPresent(); i++) coordinator.tick();

        h.assertTrue(coordinator.queue().job(retried).isEmpty(), "the retried stay leaves the queue when it ends");
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the completed retry leaves no job behind");
        h.assertTrue(events.finished.contains("stay:SUCCESS"), "the retry finishes on its own: " + events.finished);
        h.succeed();
    }

    /**
     * One accepted Retry, and the refusals that keep a stale or successful click from doing the work twice.
     */
    @GameTest(maxTicks = 300)
    public void aRetryNamesTheJobAndRefusesWhenReplayingItWouldBeWrong(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();

        h.assertValueEqual(
                coordinator.retryLast(7, "FAILED").outcome(),
                RetryPolicy.Outcome.NOTHING,
                "nothing was started in this session");
        long jobId = coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(200));
        for (int i = 0; i < 5; i++) coordinator.tick();
        coordinator.stop("test");
        coordinator.tick();

        h.assertValueEqual(
                coordinator.retryLast(jobId + 1, "FAILED").outcome(),
                RetryPolicy.Outcome.STALE,
                "a click for another job cannot replay this one");
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "a stale refusal queues nothing");
        h.assertTrue(coordinator.retryLast(jobId, "FAILED").queued(), "the failed job itself is queued again");
        h.assertValueEqual(coordinator.queue().jobCount(), 1, "exactly one job is queued");
        h.succeed();
    }

    @GameTest(maxTicks = 300)
    public void retryNeverRepeatsASuccessOrAPartlyDoneStep(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();

        long succeeded = coordinator.enqueue(stayStep(owner.getUUID()), ctx -> new StayTask(1));
        for (int i = 0; i < 40 && coordinator.queue().job(succeeded).isPresent(); i++) coordinator.tick();
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the short stay finishes on its own");
        h.assertValueEqual(
                coordinator.retryLast(succeeded, "SUCCESS").outcome(),
                RetryPolicy.Outcome.SUCCEEDED,
                "a finished job is not run twice");
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "a refused retry queues nothing");

        long partial = coordinator.enqueue(
                new QueuedStep(
                        "give_items",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new PartialWorkTask());
        for (int i = 0; i < 40 && coordinator.queue().job(partial).isPresent(); i++) coordinator.tick();
        h.assertValueEqual(
                coordinator.retryLast(partial, "FAILED").outcome(),
                RetryPolicy.Outcome.PARTIAL,
                "a step that measured part of its work is not replayed blindly");
        h.assertValueEqual(coordinator.queue().jobCount(), 0, "the partial step is not queued again");
        h.succeed();
    }

    /**
     * A committing tool that died without recording where it stopped is not replayed through either retry path: the
     * queue refuses the job and the menu answers with its own outcome, so a batch already withdrawn stays withdrawn
     * once instead of twice. A tool that commits nothing has no such entry and is retried as before.
     */
    @GameTest(maxTicks = 300)
    public void aCrashOnACommittingToolIsRefusedByBothRetryPaths(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.setCommitsWorldEffects(tool -> tool.equals("move_items"));
        coordinator.resume();
        Caller ownerCaller = new Caller(owner.getUUID(), "queue-test", AccessLevel.OWNER);
        ToolExecutor tools = GameTestToolRegistry.create(companion, () -> 32).bind(companion);

        long crashed = coordinator.enqueue(
                new QueuedStep(
                        "move_items",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new CrashOnTickTask());
        for (int i = 0;
                i < 20
                        && coordinator
                                .queue()
                                .job(crashed)
                                .filter(job -> job.state() == JobState.FAILED)
                                .isEmpty();
                i++) coordinator.tick();
        h.assertValueEqual(
                coordinator.queue().job(crashed).orElseThrow().state(),
                JobState.FAILED,
                "the crashed transfer settles failed");
        h.assertTrue(
                coordinator.retryCheckpoints().peek(crashed).isPresent(),
                "a crash on a committing tool keeps the marker that says it must not repeat");

        ToolResult queueRetry = run(tools, "queue_edit", "{\"action\":\"retry\",\"job\":" + crashed + "}", ownerCaller);
        h.assertTrue(queueRetry.error(), "the queue refuses to replay it: " + queueRetry.content());
        h.assertTrue(
                queueRetry.content().contains("move_items"),
                "the refusal names the tool whose work may already be done: " + queueRetry.content());
        h.assertValueEqual(
                coordinator.queue().job(crashed).orElseThrow().state(),
                JobState.FAILED,
                "the refused job stays failed");
        h.assertValueEqual(
                coordinator.retryLast(crashed, "FAILED").outcome(),
                RetryPolicy.Outcome.UNRECORDED,
                "the menu also refuses and says why");
        h.assertValueEqual(coordinator.queue().jobCount(), 1, "neither refusal queues a second attempt");

        long search = coordinator.enqueue(
                new QueuedStep(
                        "search_resource",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new CrashOnTickTask());
        for (int i = 0;
                i < 20
                        && coordinator
                                .queue()
                                .job(search)
                                .filter(job -> job.state() == JobState.FAILED)
                                .isEmpty();
                i++) coordinator.tick();
        h.assertTrue(
                coordinator.retryLast(search, "FAILED").queued(),
                "a crash on a tool that commits nothing is retried as before");
        h.succeed();
    }

    /**
     * A status check is a read: while a guard keeps a job waiting, asking for the queue over and over must never
     * become work for the brain. The gateway override is the same seam BrainServiceTests counts turns with.
     */
    @GameTest(maxTicks = 3600)
    public void repeatedStatusChecksDoNotMultiplyBrainEvents(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        CountingGateway gateway = new CountingGateway();
        state.sessions().setGatewayOverride(owner.getUUID(), gateway);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ExecutionCoordinator coordinator = companion.executionCoordinator();
        coordinator.resume();
        long jobId = coordinator.enqueue(
                new QueuedStep(
                        "stay",
                        new JsonObject(),
                        null,
                        List.of(new Guard.HasItem("minecraft:diamond", 64)),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        owner.getUUID(),
                        false),
                ctx -> new StayTask(200));
        for (int i = 0; i < 5; i++) coordinator.tick();
        h.assertValueEqual(
                coordinator.queue().job(jobId).orElseThrow().state(),
                JobState.PENDING,
                "the guarded job cannot run while its guard is unmet");
        h.assertTrue(
                coordinator.activeJob().map(job -> job.id() != jobId).orElse(true),
                "the guarded job must not become the active job");

        int before = gateway.requests.size();
        for (int i = 0; i < 20; i++) {
            String status = coordinator.queueSummary();
            h.assertTrue(
                    status.contains("Blocked") && status.contains("stay"),
                    "the status view keeps the waiting job: " + status);
            coordinator.tick();
        }
        h.assertValueEqual(
                gateway.requests.size(), before, "a status check must not enqueue brain events: " + gateway.requests);
        h.assertValueEqual(coordinator.queue().jobCount(), 1, "the waiting job is still queued");

        // The counter does move for a real event, so the unchanged count above is meaningful.
        state.sessions().post(owner.getUUID(), new BrainEvent.WorldNotice("queue status checked"));
        h.succeedWhen(
                () -> h.assertTrue(gateway.requests.size() > before, "a real event should reach the model gateway"));
    }

    @GameTest(maxTicks = 200)
    public void aCompletedOrdinaryDependencyDoesNotPreventStockRepairAfterDeath(GameTestHelper h) {
        var fixture = deliveryFixture(h);
        var queued = run(fixture.tools(), "queue_add", """
                {"auto_repair":true,"optimize":true,"steps":[
                  {"tool":"wait","args":"{\\"seconds\\":1}"},
                  {"tool":"give_items","args":"{\\"item\\":\\"minecraft:diamond\\",\\"count\\":2,\\"strict\\":true}",
                    "after":[1]}]}
                """, fixture.caller());
        h.assertFalse(queued.error(), queued.content());
        var delivery = fixture.runner().queue().jobs().stream()
                .filter(job -> job.tool().equals("give_items"))
                .findFirst()
                .orElseThrow();
        h.assertValueEqual(delivery.after().size(), 1, "the flat job has an ordinary dependency");
        fixture.runner()
                .restoreDeliveryDeathCarry(
                        fixture.runner().captureDeliveryDeathCarry(java.util.Set.of("minecraft:diamond")));
        fixture.runner().resume();

        h.succeedWhen(() -> {
            fixture.runner().tick();
            h.assertValueEqual(
                    fixture.runner().idleRepairInserted(), 1, "the completed wait allows a recovery acquisition");
        });
    }
}
