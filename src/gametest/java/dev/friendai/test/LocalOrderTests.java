package dev.friendai.test;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.agent.chat.CompanionRouting;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

/** Exact owner orders run through the tool registry even when the model is unavailable. */
public class LocalOrderTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void followOrderStartsWithoutAModel(GameTestHelper h) {
        var owner = online(h, "local-follow", 61);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        offline(h, owner);
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ follow me");
        h.assertValueEqual(currentTask(companion), "follow", "the order must start the follow task");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stayAndComeUseTheirTasks(GameTestHelper h) {
        var owner = online(h, "local-stay", 63);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        offline(h, owner);
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ stay");
        h.assertValueEqual(currentTask(companion), "stay", "stay");
        companion.executionCoordinator().stop("test");
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ come here");
        h.assertValueEqual(currentTask(companion), "go_to", "come");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void stopEndsTheCurrentOrder(GameTestHelper h) {
        var owner = online(h, "local-stop", 65);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        offline(h, owner);
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ stay");
        h.assertValueEqual(currentTask(companion), "stay", "stay first");
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ stop");
        String after = currentTask(companion);
        h.assertTrue(!"stay".equals(after), "stop must end the stay task, was " + after);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void chineseMovementOrdersUseTheRegistryWithoutAModel(GameTestHelper h) {
        GameTestSupport.platformAt(h, 70, 16);
        var owner = GameTestSupport.onlinePlayer(h, "local-zh", 2, 71, 2, true);
        var runtime = GameTestSupport.runtime(h);
        var requests = recordRequests(h, owner);
        var companion = runtime.companions().summon(owner.player());

        ChatRouter.onChat(runtime, owner.player(), "@ 跟着我。");
        h.assertValueEqual(currentTask(companion), "follow", "the Chinese follow order starts following");
        assertMessage(h, owner, "friendai.local_order.follow");
        int followOrder = companion.executionCoordinator().currentId();
        ChatRouter.onChat(runtime, owner.player(), "@ 停下！");
        h.assertTrue(companion.executionCoordinator().stoppedByOrder(), "the owner stop enters the stopped state");
        h.assertTrue(companion.executionCoordinator().currentId() != followOrder, "stop ends the explicit follow task");
        assertMessage(h, owner, "friendai.local_order.stop");
        ChatRouter.onChat(runtime, owner.player(), "@ 请，过来。");
        h.assertValueEqual(currentTask(companion), "go_to", "the Chinese come order starts walking to the owner");
        assertMessage(h, owner, "friendai.local_order.come");
        ChatRouter.onChat(runtime, owner.player(), "@ 等一下。");
        h.assertValueEqual(currentTask(companion), "stay", "the Chinese wait order starts waiting");
        assertMessage(h, owner, "friendai.local_order.stay");

        h.runAfterDelay(10, () -> {
            h.assertTrue(requests.isEmpty(), "the movement orders must not send a model request");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void paceOrdersKeepTheTaskAndLeavePrivateHistoryForAnAmbiguousFollowUp(GameTestHelper h) {
        GameTestSupport.platformAt(h, 72, 16);
        var owner = GameTestSupport.onlinePlayer(h, "local-pace", 2, 73, 2, true);
        var runtime = GameTestSupport.runtime(h);
        var requests = recordRequests(h, owner);
        var companion = runtime.companions().summon(owner.player());
        ChatRouter.onChat(runtime, owner.player(), "@ follow me");
        int followTask = companion.executionCoordinator().currentId();

        TestMenuRequests.voice(owner.player(), "Hurry up!");
        h.assertValueEqual(companion.paceMode().label(), "run", "the spoken order selects running");
        String run = assertMessage(h, owner, "friendai.local_order.pace_run").getString();
        ChatRouter.onChat(runtime, owner.player(), "@ 慢点。");
        h.assertValueEqual(companion.paceMode().label(), "walk", "the typed order selects walking");
        String walk = assertMessage(h, owner, "friendai.local_order.pace_walk").getString();
        h.assertValueEqual(companion.executionCoordinator().currentId(), followTask, "pace keeps the active task");

        String ambiguous = "Maybe you should speed up if the zombies get closer?";
        h.startSequence()
                .thenIdle(10)
                .thenExecute(() -> {
                    h.assertTrue(requests.isEmpty(), "the exact movement and pace orders must stay local");
                    runtime.protocolConnections().voiceLimiter().forget(owner.id());
                    TestMenuRequests.voice(owner.player(), ambiguous);
                })
                .thenWaitUntil(() -> {
                    h.assertValueEqual(requests.size(), 1, "only the ambiguous follow-up needs the model");
                    List<Message> request = requests.getFirst();
                    h.assertTrue(request.getLast().text().contains(ambiguous), "the model sees the ambiguous line");
                    h.assertTrue(
                            request.contains(Message.assistant(run, List.of())), "running confirmation in history");
                    h.assertTrue(
                            request.contains(Message.assistant(walk, List.of())), "walking confirmation in history");
                    h.assertValueEqual(
                            companion.paceMode().label(), "walk", "the ambiguous line cannot change pace locally");
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aGuestCannotOrderTheCompanion(GameTestHelper h) {
        GameTestSupport.platformAt(h, 66, 16);
        var owner = GameTestSupport.onlinePlayer(h, "local-owner", 2, 67, 2, true);
        var guest = GameTestSupport.onlinePlayer(h, "local-guest", 3, 67, 3, true);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner.player());
        offline(h, owner.player());
        ChatRouter.onChat(GameTestSupport.runtime(h), guest.player(), "@ follow me");
        h.assertTrue(companion.executionCoordinator().current().isEmpty(), "a guest must not start work");
        h.assertTrue(
                guest.drainSystemMessages().stream()
                        .anyMatch(message -> message.getString().contains("access")),
                "a guest must be told they have no access");
        String previousPace = companion.paceMode().label();
        CompanionRouting.deliver(GameTestSupport.runtime(h), guest.player(), owner.id(), "快点！", BrainEvent.Source.CHAT);
        h.assertValueEqual(companion.paceMode().label(), previousPace, "an untrusted guest cannot change pace");
        assertMessage(h, guest, "friendai.error.access");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aTrustedPlayerCanOrderMovementAndSeesTheOwnerAsTarget(GameTestHelper h) {
        GameTestSupport.platformAt(h, 74, 16);
        var owner = GameTestSupport.onlinePlayer(h, "local-target", 2, 75, 2, true);
        var trusted = GameTestSupport.onlinePlayer(h, "local-trusted", 3, 75, 3, true);
        var runtime = GameTestSupport.runtime(h);
        var requests = recordRequests(h, owner);
        var companion = runtime.companions().summon(owner.player());
        runtime.memory()
                .book(owner.id())
                .setTrusted(trusted.id(), trusted.player().getName().getString(), true, 0);

        CompanionRouting.deliver(runtime, trusted.player(), owner.id(), "follow me", BrainEvent.Source.CHAT);
        h.assertValueEqual(currentTask(companion), "follow", "a trusted player can request following");
        assertMessage(h, trusted, "friendai.local_order.follow_owner");
        CompanionRouting.deliver(runtime, trusted.player(), owner.id(), "come here", BrainEvent.Source.CHAT);
        h.assertValueEqual(currentTask(companion), "go_to", "a trusted player can request a walk");
        assertMessage(h, trusted, "friendai.local_order.come_owner");

        h.runAfterDelay(10, () -> {
            h.assertTrue(requests.isEmpty(), "trusted movement orders must stay local");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aQuestionIsNotAnOrder(GameTestHelper h) {
        var owner = online(h, "local-question", 69);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        offline(h, owner);
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ why did you follow me?");
        h.assertTrue(companion.executionCoordinator().current().isEmpty(), "a question must not start a task");
        h.succeed();
    }

    private static net.minecraft.server.level.ServerPlayer online(GameTestHelper h, String name, int y) {
        GameTestSupport.platformAt(h, y - 1, 16);
        return GameTestSupport.onlinePlayer(h, name, 2, y, 2, true).player();
    }

    private static void offline(GameTestHelper h, net.minecraft.server.level.ServerPlayer owner) {
        GameTestSupport.runtime(h)
                .sessions()
                .setGatewayOverride(
                        owner.getUUID(),
                        (system, messages, tools) ->
                                CompletableFuture.failedFuture(new IllegalStateException("offline in test")));
    }

    private static List<List<Message>> recordRequests(GameTestHelper h, GameTestSupport.OnlinePlayer owner) {
        List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());
        GameTestSupport.runtime(h).sessions().setGatewayOverride(owner.id(), (system, messages, tools) -> {
            requests.add(List.copyOf(messages));
            return CompletableFuture.completedFuture(
                    new LlmResponse("OK.", List.of(), StopReason.END, new Usage(0, 0)));
        });
        return requests;
    }

    private static Component assertMessage(GameTestHelper h, GameTestSupport.OnlinePlayer player, String key) {
        List<Component> messages = player.drainSystemMessages();
        Component message = messages.stream()
                .filter(line -> line.getContents() instanceof TranslatableContents text
                        && text.getKey().equals(key))
                .findFirst()
                .orElse(null);
        h.assertTrue(message != null, "expected " + key + " in " + messages);
        return message;
    }

    private static String currentTask(CompanionEntity companion) {
        return companion
                .executionCoordinator()
                .current()
                .map(task -> task.type())
                .orElse("");
    }
}
