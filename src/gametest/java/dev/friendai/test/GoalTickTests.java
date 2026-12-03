package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.llm.RequestUsage;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.SystemPrompt;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.features.survival.minecraft.task.GetFoodTask;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.agent.CompanionSessions;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

public class GoalTickTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 530, environment = "friendai-gametest:cost_routing")
    public void localRoutingSkipsRedundantRequests(GameTestHelper h) {
        GameTestSupport.platformAt(h, 32, 16);
        var owner = GameTestSupport.onlinePlayer(h, "local-routing", 4, 33, 4);
        var server = h.getLevel().getServer();
        var runtime = GameTestSupport.runtime(server);
        var config = fastTicks("passive");
        config.agent.plannerMode = "off";
        config.agent.recoveryCooldownSec = 0;
        config.tasks.queueBlockedNoticeSec = 5;
        config.tasks.queueDecisionReminderSec = 10;
        runtime.applyConfig(config);
        var gateway = new MeteredGateway();
        runtime.sessions().setGatewayOverride(owner.id(), gateway);
        var companion = CompanionManager.get(server).summon(owner.player());
        var coordinator = companion.executionCoordinator();
        coordinator.resume();

        for (int i = 0; i < 3; i++) {
            runtime.sessions().post(owner.id(), new BrainEvent.GoalTick("Stock the chest", List.of("2 logs missing")));
        }
        int eventRequests = gateway.requests;
        ChatRouter.onChat(runtime, owner.player(), "@ 快点");
        int actionRequests = gateway.requests - eventRequests;
        var guardedStep = new QueuedStep(
                "stay",
                new JsonObject(),
                null,
                List.of(new Guard.HasItem("minecraft:diamond", 64)),
                GuardAction.WAIT,
                FailurePolicy.ASK,
                1,
                List.of(),
                owner.id(),
                false);
        long plan = coordinator.enqueuePlan(
                "Wait for diamonds",
                List.of(guardedStep),
                List.of(context -> new StayTask(200)),
                new PlanOptions(0, FailurePolicy.ASK, 0, false));
        var foodStep = new QueuedStep(
                "get_food",
                new JsonObject(),
                null,
                List.of(),
                GuardAction.WAIT,
                FailurePolicy.ASK,
                1,
                List.of(),
                owner.id(),
                false);
        long foodPlan = coordinator.enqueuePlan(
                "Find local food", List.of(foodStep), List.of(context -> new GetFoodTask(1)), PlanOptions.DEFAULT);

        var guardedJob = coordinator.queue().jobsOfPlan(plan).getFirst();
        h.runAfterDelay(140, () -> {
            h.assertValueEqual(
                    coordinator.queue().job(guardedJob.id()).orElseThrow().state(),
                    JobState.PENDING,
                    "the guarded job must still be waiting");
            h.assertValueEqual(
                    List.of(eventRequests, actionRequests, gateway.requests - eventRequests - actionRequests),
                    List.of(1, 0, 2),
                    "one goal check, no native order call, two first notices");
            h.assertTrue(
                    gateway.notices.stream()
                            .anyMatch(line -> line.contains("plan #" + plan)
                                    && line.contains("job #" + guardedJob.id())
                                    && line.contains("diamond")),
                    "the guarded plan, its job and the unmet guard reach the model");
            h.assertTrue(
                    gateway.notices.stream()
                            .anyMatch(line ->
                                    line.contains("plan #" + foodPlan) && line.contains(GetFoodTask.NOTHING_AVAILABLE)),
                    "exhausted food gathering gives the model the actual cause");
            var chat = owner.drainSystemMessages().stream()
                    .map(message -> message.getString())
                    .toList();
            h.assertTrue(
                    chat.stream().anyMatch(line -> line.contains("Can you bring some diamonds?"))
                            && chat.stream().anyMatch(line -> line.contains("Could we look for food somewhere else?")),
                    "the first messages use the companion's words: " + chat);
            h.assertTrue(
                    chat.stream()
                            .noneMatch(line -> line.contains("job #") || line.contains(GetFoodTask.NOTHING_AVAILABLE)),
                    "chat contains no raw job or diagnostic text: " + chat);
            h.assertValueEqual(gateway.reminders, 0, "no reminder before the configured delay");
        });
        h.runAfterDelay(280, () -> {
            h.assertValueEqual(gateway.reminders, 1, "the unresolved decision receives one delayed reminder");
            var chat = owner.drainSystemMessages().stream()
                    .map(message -> message.getString())
                    .toList();
            h.assertTrue(
                    chat.stream().anyMatch(line -> line.contains("Which spot should we check for food next?")),
                    "the delayed reminder is a companion reply: " + chat);
        });
        h.runAfterDelay(500, () -> {
            h.assertValueEqual(
                    gateway.requests, 4, "a guard stays quiet and an unresolved decision gets only one reminder");
            h.assertTrue(runtime.fileLog().flushStatus().join().durable(), "flush usage for the fixture");
            h.succeed();
        });
    }

    private static final class MeteredGateway implements LlmGateway {
        private int requests;
        private int reminders;
        private final List<String> notices = new ArrayList<>();

        @Override
        public CompletableFuture<LlmResponse> complete(String prompt, List<Message> messages, List<ToolSpec> tools) {
            requests++;
            String latest = messages.getLast().text();
            String reply = "[silent]";
            if (latest.contains("Gently remind")) {
                reminders++;
                reply = "Which spot should we check for food next?";
            } else if (latest.contains("needs a decision at job #") || latest.contains("is waiting at job #")) {
                if (!tools.isEmpty()) throw new AssertionError("A status notice cannot start a repair.");
                notices.add(latest);
                reply = latest.contains(GetFoodTask.NOTHING_AVAILABLE)
                        ? "Could we look for food somewhere else?"
                        : "Can you bring some diamonds?";
            }
            return CompletableFuture.completedFuture(
                    new LlmResponse(reply, List.of(), StopReason.END, new Usage(0, 0)));
        }

        @Override
        public CompletableFuture<LlmResponse> complete(
                SystemPrompt prompt, List<Message> messages, List<ToolSpec> tools, RequestTelemetry telemetry) {
            telemetry.reportUsage(new RequestUsage("cost-02-fixture", "scripted", "fixture", 1, 0, tools.size(), null));
            return complete(prompt.text(), messages, tools);
        }
    }

    private static final class Recorder implements LlmGateway {
        final List<String> userLines = new ArrayList<>();

        @Override
        public CompletableFuture<LlmResponse> complete(
                String system, List<Message> messages, List<dev.friendai.agent.llm.model.ToolSpec> tools) {
            messages.forEach(m -> userLines.add(m.text()));
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        }

        boolean sawNudge() {
            return userLines.stream().anyMatch(line -> line.contains("is not finished"));
        }
    }

    private static dev.friendai.execution.tool.ToolResult setGoal(CompanionEntity c, ServerPlayer player) {
        String json = "{\"text\":\"get a pickaxe\"}";
        ToolCall call =
                new ToolCall("1", "set_goal", JsonParser.parseString(json).getAsJsonObject(), json, null);
        return GameTestToolRegistry.create(c, () -> 32)
                .bind(c)
                .execute(call, new Caller(player.getUUID(), "Steve", AccessLevel.OWNER));
    }

    private static ServerConfig fastTicks(String autonomy) {
        ServerConfig config = ServerConfig.defaults();
        config.agent.goalTickSec = 10;
        config.agent.autonomy = autonomy;
        // The post-turn cooldown runs on the wall clock while the goal interval runs on server ticks; a lone test
        // batch ticks far faster than real time, so a 500 ms cooldown would outlast the whole wait.
        config.brain.cooldownMs = 0;
        return config;
    }

    /**
     * "Chop twenty logs", then "stop, that's enough": the model had set a goal, the stop cancelled the work, and a
     * minute later the goal's nudge woke the planner and the companion went back to chopping. A stop order now holds
     * the nudges until new work is given. Its own environment keeps the server-wide autonomy setting to itself.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2_400, environment = "friendai-gametest:goal_tick_stop")
    public void a_stop_order_holds_goal_nudges_until_new_work(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        state.applyConfig(fastTicks("assistive"));
        CompanionSessions brains = state.sessions();
        Recorder recorder = new Recorder();
        brains.setGatewayOverride(player.getUUID(), recorder);
        CompanionEntity c = CompanionManager.get(server).summon(player);
        brains.post(player.getUUID(), new BrainEvent.WorldNotice("ready"));
        h.assertFalse(setGoal(c, player).error(), "set_goal failed");
        ToolCall stop = new ToolCall("2", "stop", JsonParser.parseString("{}").getAsJsonObject(), "{}", null);
        var stopped = GameTestToolRegistry.create(c, () -> 32)
                .bind(c)
                .execute(stop, new Caller(player.getUUID(), "Steve", AccessLevel.OWNER));
        h.assertFalse(stopped.error(), "stop failed: " + stopped.content());
        int intervalTicks = state.config().agent.goalTickSec * 20;
        h.runAfterDelay(intervalTicks + 20, () -> {
            h.assertFalse(recorder.sawNudge(), "a stop order must hold the goal's nudges; saw " + recorder.userLines);
            // New work released the hold: once it ends, the unfinished goal is nudged again.
            c.executionCoordinator().start(new dev.friendai.features.interaction.minecraft.task.WaitTask(5), "wait");
            h.succeedWhen(() -> {
                h.assertTrue(recorder.sawNudge(), "new work must release the hold; saw " + recorder.userLines);
            });
        });
    }

    /**
     * One test for both levels: the autonomy setting is server-wide, so two tests flipping it in parallel would
     * see each other's setting. First an assistive companion is nudged, then a passive one is not.
     */
    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 2_400,
            environment = "friendai-gametest:goal_tick_autonomy")
    public void assistive_companion_is_nudged_and_passive_one_is_not(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 4, 2, 4);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        state.applyConfig(fastTicks("assistive"));
        CompanionSessions brains = state.sessions();
        Recorder recorder = new Recorder();
        brains.setGatewayOverride(player.getUUID(), recorder);
        CompanionEntity c = CompanionManager.get(server).summon(player);
        brains.post(player.getUUID(), new BrainEvent.WorldNotice("ready"));
        var goalResult = setGoal(c, player);
        h.assertFalse(goalResult.error(), "set_goal failed: " + goalResult.content());
        h.assertTrue(
                state.goals().board(player.getUUID()).primary().isPresent(), "set_goal did not persist a primary goal");
        int intervalTicks = state.config().agent.goalTickSec * 20;
        h.runAfterDelay(intervalTicks + 40, () -> {
            var runner = c.executionCoordinator();
            var session = brains.find(player.getUUID()).orElse(null);
            var primary = state.goals().board(player.getUUID()).primary().orElseThrow();
            h.assertTrue(
                    recorder.sawNudge(),
                    "an idle companion with a goal should be nudged; saw " + recorder.userLines
                            + "; owner=" + c.owner().isPresent()
                            + ", thinking=" + (session != null && session.isThinking())
                            + ", work=" + runner.hasWork()
                            + ", jobs=" + runner.queue().jobCount()
                            + ", active=" + runner.queue().active().isPresent()
                            + ", paused=" + runner.paused()
                            + ", suspended=" + runner.suspended()
                            + ", sleeping=" + c.isSleeping()
                            + ", target=" + (c.getTarget() != null)
                            + ", goal=" + primary.status()
                            + ", autonomy=" + state.config().agent.autonomy
                            + ", interval=" + state.config().agent.goalTickSec
                            + ", serverTicks=" + server.getTickCount()
                            + ", levelTicks=" + h.getLevel().getGameTime());
            state.applyConfig(fastTicks("passive"));
            int before = recorder.userLines.size();
            int passiveIntervalTicks = state.config().agent.goalTickSec * 20;
            h.runAfterDelay(passiveIntervalTicks * 2 + 20, () -> {
                long nudgesAfter = recorder.userLines.subList(before, recorder.userLines.size()).stream()
                        .filter(line -> line.contains("is not finished"))
                        .count();
                h.assertTrue(
                        nudgesAfter == 0,
                        "a passive companion must not start on its own; saw "
                                + recorder.userLines.subList(before, recorder.userLines.size()));
                h.succeed();
            });
        });
    }
}
