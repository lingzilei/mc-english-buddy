package dev.friendai.test;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.QueueSave;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.agent.tools.FriendaiTools;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.server.execution.tools.TaskToolRuntime;
import dev.friendai.server.memory.TrustConfirmations;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.task.TaskContext;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Trust changes asked for in chat or voice: owner-only tools, confirmation outside the model. */
public class TrustTests {
    /** A mock player whose connection stays open, so system messages can be read back. */
    record Mock(ServerPlayer player, EmbeddedChannel channel) {}

    /** Answers every brain request with text and records the last message of each request. */
    private static final class Recorder implements LlmGateway {
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            return CompletableFuture.completedFuture(new LlmResponse("ok", List.of(), StopReason.END, new Usage(0, 0)));
        }

        boolean contains(String text) {
            synchronized (requests) {
                return requests.stream()
                        .anyMatch(request -> !request.isEmpty()
                                && request.get(request.size() - 1).text().contains(text));
            }
        }
    }

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static Mock mockPlayerNamed(GameTestHelper h, String name, double x, double y, double z) {
        var online = GameTestSupport.onlinePlayer(h, name, x, y, z);
        return new Mock(online.player(), online.channel());
    }

    private static List<Component> drainMessages(EmbeddedChannel channel) {
        List<Component> messages = new ArrayList<>();
        Object packet;
        while ((packet = channel.outboundMessages().poll()) != null) {
            if (packet instanceof ClientboundSystemChatPacket chat) {
                messages.add(chat.content());
            }
        }
        return messages;
    }

    private static boolean containsKey(Component component, String key) {
        if (component.getContents() instanceof TranslatableContents translatable
                && translatable.getKey().equals(key)) {
            return true;
        }
        for (Component sibling : component.getSiblings()) {
            if (containsKey(sibling, key)) {
                return true;
            }
        }
        return false;
    }

    private static CompanionEntity summon(ServerPlayer owner) {
        return CompanionManager.get(owner.level().getServer()).summon(owner);
    }

    private static ToolResult runTool(ServerPlayer owner, String name, String json) {
        return GameTestSupport.runtime(owner.level().getServer()).sessions().runTool(owner.getUUID(), name, json);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void trustToolOpensRequest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        Mock target = mockPlayerNamed(h, unique("target"), 5, 2, 2);
        summon(owner.player());
        drainMessages(owner.channel());

        String targetName = target.player().getName().getString();
        ToolResult result = runTool(owner.player(), "trust_player", "{\"name\":\"" + targetName + "\"}");

        h.assertTrue(!result.error(), "result was " + result.content());
        h.assertTrue(
                result.content().startsWith("asked the owner to confirm (request #"), "result was " + result.content());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        h.assertTrue(
                !state.memory()
                        .book(owner.player().getUUID())
                        .isTrusted(target.player().getUUID()),
                "trust must not change before the owner confirms");
        List<Component> messages = drainMessages(owner.channel());
        h.assertTrue(
                messages.stream().anyMatch(m -> containsKey(m, "friendai.trust.ask.add")), "owner got " + messages);
        h.assertTrue(
                messages.stream().anyMatch(m -> containsKey(m, "friendai.trust.button.confirm")),
                "owner got " + messages);
        h.assertTrue(state.trust().current(owner.player().getUUID()).isPresent(), "a request should be open");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void trustToolUnknownName(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        summon(owner.player());
        String missing = unique("Zed");
        ToolResult result = runTool(owner.player(), "trust_player", "{\"name\":\"" + missing + "\"}");
        h.assertTrue(
                result.error() && result.content().equals("I don't know a player called " + missing),
                "result was " + result.content());
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void trustToolAlreadyTrusted(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        Mock target = mockPlayerNamed(h, unique("target"), 5, 2, 2);
        summon(owner.player());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        String targetName = target.player().getName().getString();
        state.memory().book(owner.player().getUUID()).setTrusted(target.player().getUUID(), targetName, true, 0);

        ToolResult result = runTool(owner.player(), "trust_player", "{\"name\":\"" + targetName + "\"}");

        h.assertTrue(
                !result.error() && result.content().equals(targetName + " is already trusted"),
                "result was " + result.content());
        h.assertTrue(state.trust().current(owner.player().getUUID()).isEmpty(), "no request should open");
        h.succeed();
    }

    @GameTest
    public void trustToolsHiddenFromTrusted(GameTestHelper h) {
        List<String> trusted = FriendaiTools.create(() -> 32).specs(AccessLevel.TRUSTED).stream()
                .map(ToolSpec::name)
                .toList();
        List<String> owner = FriendaiTools.create(() -> 32).specs(AccessLevel.OWNER).stream()
                .map(ToolSpec::name)
                .toList();
        h.assertTrue(
                !trusted.contains("trust_player") && !trusted.contains("untrust_player"),
                "trusted tools were " + trusted);
        h.assertTrue(owner.contains("trust_player") && owner.contains("untrust_player"), "owner tools were " + owner);
        h.succeed();
    }

    private static Recorder gateway(GameTestHelper h, ServerPlayer owner) {
        Recorder recorder = new Recorder();
        GameTestSupport.runtime(h.getLevel().getServer()).sessions().setGatewayOverride(owner.getUUID(), recorder);
        return recorder;
    }

    /** A test-private confirmation queue, so a synthetic future tick cannot expire another test's request. */
    private static TrustConfirmations isolated(GameTestHelper h) {
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        return new TrustConfirmations(h.getLevel().getServer(), state.memory(), state.sessions(), state::config);
    }

    @GameTest(maxTicks = 3600)
    public void yesConfirms(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        Mock target = mockPlayerNamed(h, unique("target"), 5, 2, 2);
        summon(owner.player());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        Recorder recorder = gateway(h, owner.player());
        String name = target.player().getName().getString();
        state.trust().request(owner.player(), target.player().getUUID(), name, true);

        h.assertTrue(state.trust().answer(owner.player(), "да"), "да should confirm");
        h.assertTrue(
                state.memory()
                        .book(owner.player().getUUID())
                        .isTrusted(target.player().getUUID()),
                "the target should be trusted");
        h.succeedWhen(() -> h.assertTrue(
                recorder.contains("[event] Your owner "
                        + owner.player().getName().getString() + " confirmed: " + name + " is now trusted"),
                "requests were " + recorder.requests));
    }

    @GameTest(maxTicks = 3600)
    public void noCancels(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        Mock target = mockPlayerNamed(h, unique("target"), 5, 2, 2);
        summon(owner.player());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        Recorder recorder = gateway(h, owner.player());
        String name = target.player().getName().getString();
        state.trust().request(owner.player(), target.player().getUUID(), name, true);

        h.assertTrue(state.trust().answer(owner.player(), "нет"), "нет should cancel");
        h.assertTrue(
                !state.memory()
                        .book(owner.player().getUUID())
                        .isTrusted(target.player().getUUID()),
                "the target must not become trusted");
        h.assertTrue(state.trust().current(owner.player().getUUID()).isEmpty(), "the request is gone");
        h.succeedWhen(() -> h.assertTrue(
                recorder.contains("[event] Your owner "
                        + owner.player().getName().getString() + " cancelled the trust change for " + name),
                "requests were " + recorder.requests));
    }

    @GameTest(maxTicks = 100)
    public void sentenceDoesNotConfirm(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        Mock target = mockPlayerNamed(h, unique("target"), 5, 2, 2);
        summon(owner.player());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        state.trust()
                .request(
                        owner.player(),
                        target.player().getUUID(),
                        target.player().getName().getString(),
                        true);

        h.assertTrue(!state.trust().answer(owner.player(), "да, и принеси дерево"), "a sentence is not a confirmation");
        h.assertTrue(state.trust().current(owner.player().getUUID()).isPresent(), "the request stays open");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void otherPlayersAnswerIgnored(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        Mock target = mockPlayerNamed(h, unique("target"), 5, 2, 2);
        Mock other = mockPlayerNamed(h, unique("other"), 4, 2, 4);
        summon(owner.player());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        state.trust()
                .request(
                        owner.player(),
                        target.player().getUUID(),
                        target.player().getName().getString(),
                        true);

        h.assertTrue(!state.trust().answer(other.player(), "yes"), "another player's yes must be ignored");
        h.assertTrue(state.trust().current(owner.player().getUUID()).isPresent(), "the owner's request stays open");
        h.succeed();
    }

    @GameTest(maxTicks = 3600)
    public void yesWithoutRequestRoutes(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        summon(owner.player());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        Recorder recorder = gateway(h, owner.player());

        h.assertTrue(!state.trust().answer(owner.player(), "да"), "nothing to confirm");
        ChatRouter.onChat(ServerRuntimeRegistry.getOrCreate(h.getLevel().getServer()), owner.player(), "Friendai, да");
        h.succeedWhen(() -> h.assertTrue(recorder.contains("]: да"), "requests were " + recorder.requests));
    }

    @GameTest(maxTicks = 100)
    public void staleCommandFails(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        summon(owner.player());
        drainMessages(owner.channel());

        var dispatcher = h.getLevel().getServer().getCommands().getDispatcher();
        int result;
        try {
            result = dispatcher.execute(dispatcher.parse(
                    "friendai pending confirm 999", owner.player().createCommandSourceStack()));
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new AssertionError(e);
        }

        h.assertTrue(result == 0, "result was " + result);
        List<Component> messages = drainMessages(owner.channel());
        h.assertTrue(messages.stream().anyMatch(m -> containsKey(m, "friendai.trust.none")), "owner got " + messages);
        h.succeed();
    }

    @GameTest(maxTicks = 3600)
    public void confirmAfterTargetLeft(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        Mock target = mockPlayerNamed(h, unique("target"), 5, 2, 2);
        summon(owner.player());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        gateway(h, owner.player());
        UUID targetId = target.player().getUUID();
        String name = target.player().getName().getString();
        state.trust().request(owner.player(), targetId, name, true);

        h.getLevel().getServer().getPlayerList().remove(target.player());
        h.assertTrue(state.trust().answer(owner.player(), "yes"), "yes should still confirm");
        h.assertTrue(
                state.memory().book(owner.player().getUUID()).isTrusted(targetId),
                "trust is applied by UUID even after the target left");
        h.succeed();
    }

    @GameTest(maxTicks = 3600)
    public void untrustFlow(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        Mock target = mockPlayerNamed(h, unique("target"), 5, 2, 2);
        summon(owner.player());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        gateway(h, owner.player());
        String name = target.player().getName().getString();
        state.memory().book(owner.player().getUUID()).setTrusted(target.player().getUUID(), name, true, 0);

        ToolResult result = runTool(owner.player(), "untrust_player", "{\"name\":\"" + name + "\"}");
        h.assertTrue(
                !result.error() && result.content().startsWith("asked the owner to confirm (request #"),
                "result was " + result.content());
        h.assertTrue(state.trust().answer(owner.player(), "yes"), "yes should confirm");
        h.assertTrue(
                !state.memory()
                        .book(owner.player().getUUID())
                        .isTrusted(target.player().getUUID()),
                "the target should no longer be trusted");
        h.succeed();
    }

    @GameTest(maxTicks = 3600)
    public void expiryNotifies(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        Mock target = mockPlayerNamed(h, unique("target"), 5, 2, 2);
        summon(owner.player());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        Recorder recorder = gateway(h, owner.player());
        String name = target.player().getName().getString();
        TrustConfirmations confirmations = isolated(h);
        confirmations.request(owner.player(), target.player().getUUID(), name, true);
        drainMessages(owner.channel());

        confirmations.tick(System.currentTimeMillis() + 61_000);

        h.assertTrue(confirmations.current(owner.player().getUUID()).isEmpty(), "the request should be gone");
        List<Component> messages = drainMessages(owner.channel());
        h.assertTrue(
                messages.stream().anyMatch(m -> containsKey(m, "friendai.trust.expired")), "owner got " + messages);
        h.succeedWhen(() -> h.assertTrue(
                recorder.contains("[event] the trust request for " + name + " expired"),
                "requests were " + recorder.requests));
    }

    @GameTest(maxTicks = 100)
    public void expiryWhileOwnerOfflineDoesNotWakeBrain(GameTestHelper h) {
        Mock owner = mockPlayerNamed(h, unique("owner"), 2, 2, 2);
        Mock target = mockPlayerNamed(h, unique("target"), 5, 2, 2);
        summon(owner.player());
        Recorder recorder = gateway(h, owner.player());
        TrustConfirmations confirmations = isolated(h);
        confirmations.request(
                owner.player(),
                target.player().getUUID(),
                target.player().getName().getString(),
                true);
        h.getLevel().getServer().getPlayerList().remove(owner.player());

        confirmations.tick(System.currentTimeMillis() + 61_000);

        h.runAfterDelay(20, () -> {
            h.assertTrue(
                    recorder.requests.isEmpty(),
                    "an offline owner's expiry must not wake the brain: " + recorder.requests);
            h.succeed();
        });
    }

    /**
     * A job queued by a trusted player must not run after the owner revoked that trust: the activation boundary rechecks
     * the requester's current access, not the access it had when the tool call was accepted.
     */
    @GameTest(maxTicks = 200)
    public void queuedJobRefusesAfterTrustIsRevoked(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer friend = GameTestSupport.mockPlayerAt(h, 3, 2, 3);
        ServerRuntime state = GameTestSupport.runtime(h);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        state.memory()
                .book(owner.getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), true, 0);

        ExecutionCoordinator runner = companion.executionCoordinator();
        runner.resume();
        long blocker = runner.enqueue(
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
                context -> new StayTask(60));
        for (int i = 0;
                i < 5 && !runner.activeJob().map(job -> job.id() == blocker).orElse(false);
                i++) {
            runner.tick();
        }
        h.assertTrue(
                runner.activeJob().map(job -> job.id() == blocker).orElse(false),
                "the blocking job should be running before the probe is queued");

        AtomicInteger created = new AtomicInteger();
        TaskToolDefinition definition = new TaskToolDefinition(
                "stay",
                "stay",
                new JsonObject(),
                (subject, args) -> {
                    created.incrementAndGet();
                    return new StayTask(20);
                },
                null,
                false,
                AccessLevel.TRUSTED,
                TaskToolDefinition.QueueTraits.DEFAULT,
                true,
                false,
                ToolCatalog.defaults().meta("stay").orElseThrow());
        ToolResult queued = TaskToolRuntime.tool(definition, state.sessions())
                .execute(
                        companion,
                        new Caller(friend.getUUID(), friend.getName().getString(), AccessLevel.TRUSTED),
                        new JsonObject());
        h.assertTrue(!queued.error(), "queueing should succeed: " + queued.content());
        h.assertTrue(
                queued.content().contains("queued behind"),
                "the probe must wait behind the blocker: " + queued.content());
        long probe = runner.queue().jobs().stream()
                .filter(job -> friend.getUUID().equals(job.principal()))
                .mapToLong(job -> job.id())
                .max()
                .orElseThrow();
        int afterEnqueue = created.get();
        h.assertValueEqual(afterEnqueue, 1, "queueing creates the task once, activation creates it again");

        state.memory()
                .book(owner.getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), false, 0);
        var restored = state.sessions()
                .taskRestoreRegistry()
                .stepFactories(runner.queue())
                .get(probe);
        h.assertTrue(restored != null, "a restored job should have a factory");
        h.assertTrue(
                !restored.authorized(new TaskContext(companion, (ServerLevel) companion.level())),
                "a restored job must also refuse revoked access");
        List<Long> ran = new ArrayList<>();
        h.succeedWhen(() -> {
            runner.tick();
            runner.activeJob().ifPresent(active -> {
                if (ran.isEmpty() || ran.getLast() != active.id()) ran.add(active.id());
            });
            JobState probeState =
                    runner.queue().job(probe).map(job -> job.state()).orElse(null);
            h.assertTrue(
                    probeState == null
                            || probeState == JobState.FAILED
                            || probeState == JobState.CANCELLED
                            || probeState == JobState.DONE,
                    "the revoked job is still pending: " + probeState);
            h.assertValueEqual(created.get(), afterEnqueue, "a queued job ran after its requester lost access");
            h.assertTrue(!ran.contains(probe), "the revoked job became the active task: " + ran);
        });
    }

    /** A queued step only a currently trusted player may run, like every production task tool. */
    private static dev.friendai.task.plan.StepFactory trustedStep(UUID principal, dev.friendai.task.Task task) {
        return new dev.friendai.task.plan.StepFactory() {
            @Override
            public dev.friendai.task.Task create(TaskContext context) {
                return task;
            }

            @Override
            public boolean authorized(TaskContext context) {
                return context.currentCaller(principal).access().allows(AccessLevel.TRUSTED);
            }
        };
    }

    /**
     * A revoked requester's task that still owns the body must stop on the trust change, not at the next natural
     * boundary: nothing after the revocation may be done in that player's name.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void runningWorkStopsWhenItsGrantIsRevoked(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer friend = GameTestSupport.mockPlayerAt(h, 3, 2, 3);
        ServerRuntime state = GameTestSupport.runtime(h);
        CompanionEntity companion = summon(owner);
        state.memory()
                .book(owner.getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), true, 0);
        ExecutionCoordinator runner = companion.executionCoordinator();
        runner.resume();
        StayTask stay = new StayTask(600);
        long job = runner.enqueue(
                new QueuedStep(
                        "stay",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        friend.getUUID(),
                        false),
                trustedStep(friend.getUUID(), stay));
        for (int i = 0;
                i < 5 && runner.activeJob().map(active -> active.id() != job).orElse(true);
                i++) runner.tick();
        h.assertTrue(runner.activeJob().map(active -> active.id() == job).orElse(false), "the trusted task must run");

        state.memory()
                .book(owner.getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), false, 0);
        state.sessions().authorityChanged(owner.getUUID());

        h.assertValueEqual(runner.activeJob().isPresent(), false, "revoked work kept the body");
        h.assertTrue(runner.current().orElse(null) != stay, "revoked work is still the current task");
        h.assertTrue(
                runner.queue().job(job).isEmpty(), "revoked work must leave the queue instead of staying runnable");
        int[] ticksAfterRevocation = {0};
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(runner.current().orElse(null) != stay, "revoked work was started again");
            ticksAfterRevocation[0]++;
            h.assertTrue(ticksAfterRevocation[0] > 5, "the revoked order needs a few ticks to prove it stays stopped");
        });
    }

    /**
     * A task frozen behind an urgent one must not resume once its grant is gone: the trust change reaches the frozen
     * slot too, so the resume boundary cannot hand back authority the owner withdrew.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void frozenWorkNeverResumesAfterItsGrantIsRevoked(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer friend = GameTestSupport.mockPlayerAt(h, 3, 2, 3);
        ServerRuntime state = GameTestSupport.runtime(h);
        CompanionEntity companion = summon(owner);
        state.memory()
                .book(owner.getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), true, 0);
        ExecutionCoordinator runner = companion.executionCoordinator();
        runner.resume();
        StayTask stay = new StayTask(600);
        long job = runner.enqueue(
                new QueuedStep(
                        "stay",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        friend.getUUID(),
                        false),
                trustedStep(friend.getUUID(), stay));
        for (int i = 0;
                i < 5 && runner.activeJob().map(active -> active.id() != job).orElse(true);
                i++) runner.tick();
        h.assertTrue(runner.activeJob().map(active -> active.id() == job).orElse(false), "the trusted task must run");
        // An urgent direct task takes the body; the trusted job is frozen, not cancelled.
        runner.start(new StayTask(30), "stay");
        h.assertTrue(
                runner.current().map(task -> task.type()).orElse("").equals("stay"), "the urgent task holds the body");

        state.memory()
                .book(owner.getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), false, 0);
        state.sessions().authorityChanged(owner.getUUID());

        h.assertTrue(
                runner.queue().job(job).isEmpty(),
                "the frozen revoked job must be settled now: "
                        + runner.queue().job(job).map(Job::state));
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(runner.current().orElse(null) != stay, "the revoked frozen job resumed");
        });
    }

    /**
     * A checkpoint waiting for its owner must not start after the grant it was saved under is gone: the restore slot
     * is rechecked like a resume, so the pending task is dropped before the owner's return can start it.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void restoredWorkWaitingForItsOwnerIsRefusedAfterRevocation(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer friend = GameTestSupport.mockPlayerAt(h, 3, 2, 3);
        ServerRuntime state = GameTestSupport.runtime(h);
        CompanionEntity companion = summon(owner);
        state.memory()
                .book(owner.getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), true, 0);
        ExecutionCoordinator runner = companion.executionCoordinator();
        runner.resume();
        StayTask stay = new StayTask(600);
        long job = runner.enqueue(
                new QueuedStep(
                        "stay",
                        new JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        friend.getUUID(),
                        false),
                trustedStep(friend.getUUID(), stay));
        for (int i = 0;
                i < 5 && runner.activeJob().map(active -> active.id() != job).orElse(true);
                i++) runner.tick();
        h.assertTrue(runner.activeJob().map(active -> active.id() == job).orElse(false), "the trusted task must run");
        // The owner leaves: the restored task is held back until they return.
        runner.suspend();
        runner.installRestoredState(
                new QueueSave.Decoded(runner.queue(), job),
                java.util.Map.of(job, trustedStep(friend.getUUID(), stay)),
                java.util.Map.of(),
                stay);

        state.memory()
                .book(owner.getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), false, 0);
        state.sessions().authorityChanged(owner.getUUID());
        h.assertTrue(
                runner.queue().job(job).isEmpty(),
                "the waiting checkpoint must be settled: "
                        + runner.queue().job(job).map(Job::state));

        runner.resume();
        h.assertTrue(runner.current().orElse(null) != stay, "a revoked checkpoint started when its owner returned");
        h.succeed();
    }
}
