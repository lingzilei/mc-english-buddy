package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LiveVoiceTurn;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolAccept;
import dev.friendai.protocol.ProtocolBootstrapCodec;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.ProtocolVersion;
import dev.friendai.protocol.speech.CompanionSpeechProtocolViewCodec;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.agent.chat.CompanionRouting;
import dev.friendai.server.net.VoiceTranscriptHandler;
import dev.friendai.transport.payload.ProtocolHelloS2CPayload;
import dev.friendai.transport.payload.ProtocolViewS2CPayload;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.impl.networking.RegistrationPayload;
import net.fabricmc.fabric.impl.networking.server.ServerNetworkingImpl;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

/** Exact owner orders run through the tool registry even when the model is unavailable. */
public class LocalOrderTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 240)
    public void ownerCanTalkToOneCompanionAtDistanceAndAcrossDimensions(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var owner = GameTestSupport.onlinePlayer(h, "remote-owner", 2, 2, 2, true);
        var guest = GameTestSupport.onlinePlayer(h, "remote-guest", 4, 2, 4, true);
        var player = owner.player();
        var requests = recordRequests(h, owner);
        var companion = runtime.companions().summon(player);
        enableSpeech(h, owner);
        enableSpeech(h, guest);
        player.teleportTo(companion.getX() + 300, companion.getY(), companion.getZ());
        guest.player().teleportTo(player.getX() + 2, player.getY(), player.getZ());

        String name = companion.getName().getString();
        ChatRouter.onChat(runtime, guest.player(), "@ can you hear the guest?");
        ChatRouter.onChat(runtime, player, "@ follow me");
        h.assertValueEqual(currentTask(companion), "follow", "a long-distance order starts physical following");
        ChatRouter.onChat(runtime, player, name + "你在哪？");
        var live = new ArrayList<LiveVoiceTurn.Result>();
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(
                        requests.stream()
                                .anyMatch(lines -> lines.getLast().text().endsWith("你在哪？")),
                        "addressed chat must reach the owner’s companion beyond the maximum hearing range"))
                .thenExecute(() -> {
                    assertSpeech(h, owner, "OK.");
                    assertSpeech(h, guest);
                    h.assertTrue(
                            requests.stream()
                                    .flatMap(List::stream)
                                    .noneMatch(line -> line.text().contains("hear the guest")),
                            "the guest stays out of range");
                    var nether = h.getLevel().getServer().getLevel(Level.NETHER);
                    h.assertTrue(nether != null, "a real second dimension is required");
                    player.teleportTo(nether, 8.5, 80, 8.5, Set.of(), 0, 0, false);
                    TestMenuRequests.voice(player, "Please stay here.");
                    h.assertValueEqual(currentTask(companion), "stay", "push-to-talk must reach the other dimension");
                    runtime.protocolConnections().voiceLimiter().forget(owner.id());
                    VoiceTranscriptHandler.handleDelegated(
                            runtime, player, "What do you see there?", new LiveVoiceTurn(List.of(), live::add));
                })
                .thenWaitUntil(() -> h.assertValueEqual(
                        live, List.of(new LiveVoiceTurn.Result(true, "OK.")), "cross-dimension Live reply"))
                .thenExecute(() -> {
                    ChatRouter.onChat(runtime, player, "@ come here");
                    h.assertValueEqual(
                            currentTask(companion),
                            "travel_through_portal",
                            "a cross-dimension come order must attempt a normal portal trip");
                    h.assertTrue(companion.level() == h.getLevel(), "the order must not teleport the companion");
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 150)
    public void anExplicitNearbyGuestAddressStillWorksWithARemoteCompanionOfYourOwn(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var visitor = GameTestSupport.onlinePlayer(h, "remote-visitor", 2, 2, 2, true);
        runtime.companions()
                .summon(visitor.player())
                .teleportTo(
                        visitor.player().getX() + 300,
                        visitor.player().getY(),
                        visitor.player().getZ());
        var theirRequests = recordRequests(h, visitor);
        var host = GameTestSupport.onlinePlayer(h, "remote-visited", 4, 2, 4, true);
        var nearby = runtime.companions().summon(host.player());
        nearby.setCustomName(Component.literal("Loca"));
        var guestRequests = recordRequests(h, host);

        ChatRouter.onChat(runtime, visitor.player(), "Loca, where are you?");
        h.succeedWhen(() -> {
            h.assertTrue(
                    guestRequests.stream()
                            .anyMatch(lines -> lines.getLast().text().endsWith("where are you?")),
                    "the addressed nearby companion should hear its guest");
            h.assertTrue(theirRequests.isEmpty(), "the visitor's remote companion was not addressed");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, environment = "friendai-gametest:owner_voice_range")
    public void disablingRemoteContactRestoresTheOwnerHearingLimit(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.ownerRemote = false;
        runtime.applyConfig(config);
        var owner = GameTestSupport.onlinePlayer(h, "local-only-owner", 2, 2, 2, true);
        var companion = runtime.companions().summon(owner.player());
        owner.player().teleportTo(companion.getX() + 300, companion.getY(), companion.getZ());
        ChatRouter.onChat(runtime, owner.player(), "@ hello");
        assertMessage(h, owner, "friendai.companion.too_far");
        h.succeed();
    }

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
        ChatRouter.onChat(runtime, owner.player(), "@ 等一下。");
        h.assertValueEqual(currentTask(companion), "stay", "the Chinese wait order starts waiting");
        assertMessage(h, owner, "friendai.local_order.stay");
        ChatRouter.onChat(runtime, owner.player(), "@ 请，过来。");
        h.assertValueEqual(currentTask(companion), "go_to", "the Chinese come order starts walking to the owner");
        assertMessage(h, owner, "friendai.local_order.come");

        h.runAfterDelay(10, () -> {
            h.assertTrue(requests.isEmpty(), "the movement orders must not send a model request");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void waitWhileMiningReachesTheModelWithoutInterrupting(GameTestHelper h) {
        GameTestSupport.platformAt(h, 76, 16);
        h.setBlock(5, 77, 2, Blocks.CHERRY_LOG);
        var owner = GameTestSupport.onlinePlayer(h, "local-mining", 2, 77, 2, true);
        var runtime = GameTestSupport.runtime(h);
        var requests = recordRequests(h, owner);
        var companion = runtime.companions().summon(owner.player());
        var runner = companion.executionCoordinator();
        var started = runtime.sessions().runTool(owner.id(), "mine_blocks", "{\"block\":\"cherry_log\",\"count\":1}");
        h.assertFalse(started.error(), "mining starts: " + started.content());
        h.assertValueEqual(runner.currentToolName(), "mine_blocks", "mining is active when the owner speaks");
        int miningTask = runner.currentId();

        ChatRouter.onChat(runtime, owner.player(), "@ 等一下。");
        h.assertValueEqual(runner.currentId(), miningTask, "a casual wait must keep the running mining task");
        h.startSequence()
                .thenWaitUntil(() -> {
                    h.assertValueEqual(requests.size(), 1, "the owner line goes to the model once");
                    h.assertTrue(
                            requests.getFirst().getLast().text().contains("等一下。"), "the model sees the original line");
                })
                .thenExecute(() -> {
                    h.assertValueEqual(runner.currentId(), miningTask, "the mining task continues after the wait");
                    ChatRouter.onChat(runtime, owner.player(), "@ 别动！");
                    h.assertTrue(runner.stoppedByOrder(), "an explicit stop takes effect immediately");
                    h.assertTrue(runner.currentId() != miningTask, "the explicit stop ends mining");
                    assertMessage(h, owner, "friendai.local_order.stop");
                    h.assertValueEqual(requests.size(), 1, "the explicit stop needs no model request");
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void spokenWaitReachesTheModelWhileAPlanWaitsForItsNextAction(GameTestHelper h) {
        GameTestSupport.platformAt(h, 78, 16);
        var owner = GameTestSupport.onlinePlayer(h, "local-plan", 2, 79, 2, true);
        var runtime = GameTestSupport.runtime(h);
        var requests = recordRequests(h, owner);
        var companion = runtime.companions().summon(owner.player());
        var runner = companion.executionCoordinator();
        ChatRouter.onChat(runtime, owner.player(), "@ follow me");
        int follow = runner.currentId();
        var guarded = new QueuedStep(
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
        long plan = runner.enqueuePlan(
                "Wait for supplies",
                List.of(guarded),
                List.of(context -> new StayTask(200)),
                new PlanOptions(0, FailurePolicy.ASK, 0, false));
        h.assertValueEqual(runner.currentId(), follow, "the plan is between actions and only follow is running");

        TestMenuRequests.voice(owner.player(), "Wait a second!");
        h.assertValueEqual(runner.currentId(), follow, "a casual wait must not start a local stay during the plan");
        h.succeedWhen(() -> {
            h.assertTrue(runner.queue().plan(plan).isPresent(), "the pending plan is kept");
            h.assertValueEqual(requests.size(), 1, "the spoken wait goes to the model once");
            h.assertTrue(
                    requests.getFirst().getLast().text().contains("Wait a second!"), "the model sees the transcript");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void idleAndFollowingCompanionsWaitLocally(GameTestHelper h) {
        GameTestSupport.platformAt(h, 80, 16);
        var owner = GameTestSupport.onlinePlayer(h, "local-wait", 2, 81, 2, true);
        var runtime = GameTestSupport.runtime(h);
        var requests = recordRequests(h, owner);
        var companion = runtime.companions().summon(owner.player());
        companion.setFollowMode(false);
        h.assertTrue(companion.executionCoordinator().current().isEmpty(), "the companion starts idle");

        ChatRouter.onChat(runtime, owner.player(), "@ 等我一下。");
        h.assertValueEqual(currentTask(companion), "stay", "the idle companion waits");
        assertMessage(h, owner, "friendai.local_order.stay");
        ChatRouter.onChat(runtime, owner.player(), "@ follow me");
        h.assertValueEqual(currentTask(companion), "follow", "the companion is only following");
        TestMenuRequests.voice(owner.player(), "wait a moment");
        h.assertValueEqual(currentTask(companion), "stay", "the following companion waits");
        assertMessage(h, owner, "friendai.local_order.stay");

        h.runAfterDelay(10, () -> {
            h.assertTrue(requests.isEmpty(), "both wait orders stay local");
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

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 200,
            environment = "friendai-gametest:local_order_language")
    public void nativeConfirmationsUseTheCompanionLanguage(GameTestHelper h) throws IOException {
        GameTestSupport.platformAt(h, 76, 16);
        var owner = GameTestSupport.onlinePlayer(h, "local-language", 2, 77, 2, true);
        var player = owner.player();
        useChineseClient(player);
        var runtime = GameTestSupport.runtime(h);
        runtime.config().companion.language = "en";
        var requests = recordRequests(h, owner);
        runtime.companions().summon(player);
        enableSpeech(h, owner);

        var live = new ArrayList<LiveVoiceTurn.Result>();
        String followKey = "friendai.local_order.follow";
        String comeKey = "friendai.local_order.come";
        String stayKey = "friendai.local_order.stay";
        String englishFollow = shippedText("en_us", followKey);
        String englishCome = shippedText("en_us", comeKey);
        String englishStay = shippedText("en_us", stayKey);
        String chineseFollow = shippedText("zh_cn", followKey);
        String chineseCome = shippedText("zh_cn", comeKey);
        String chineseStay = shippedText("zh_cn", stayKey);

        Language previous = Language.getInstance();
        // An integrated server shares the client's global Language. Swap it for only these synchronous orders.
        Language.inject(new ConfirmationLanguage(
                previous, Map.of(followKey, chineseFollow, comeKey, chineseCome, stayKey, chineseStay)));
        try {
            ChatRouter.onChat(runtime, player, "@ 过来。");
            h.assertValueEqual(currentTask(runtime.companions().find(owner.id()).orElseThrow()), "go_to", "come task");
            assertChatText(h, owner, englishCome);
            TestMenuRequests.voice(player, "跟着我。");
            assertSpeech(h, owner, englishFollow);
            assertChatText(h, owner, englishFollow);
            runtime.protocolConnections().voiceLimiter().forget(owner.id());
            VoiceTranscriptHandler.handleDelegated(runtime, player, "等一下。", new LiveVoiceTurn(List.of(), live::add));
            h.assertValueEqual(live, List.of(new LiveVoiceTurn.Result(true, englishStay)), "English Live confirmation");
            assertChatText(h, owner, englishStay);
        } finally {
            Language.inject(previous);
        }

        runtime.config().companion.language = "zh-CN";
        runtime.protocolConnections().voiceLimiter().forget(owner.id());
        TestMenuRequests.voice(player, "Follow me.");
        assertSpeech(h, owner, chineseFollow);
        assertChatText(h, owner, chineseFollow);
        live.clear();
        runtime.protocolConnections().voiceLimiter().forget(owner.id());
        VoiceTranscriptHandler.handleDelegated(runtime, player, "Stay here.", new LiveVoiceTurn(List.of(), live::add));
        h.assertValueEqual(live, List.of(new LiveVoiceTurn.Result(true, chineseStay)), "Chinese Live confirmation");
        assertChatText(h, owner, chineseStay);

        h.startSequence()
                .thenIdle(10)
                .thenExecute(() -> {
                    h.assertTrue(requests.isEmpty(), "exact orders stay local");
                    runtime.protocolConnections().voiceLimiter().forget(owner.id());
                    TestMenuRequests.voice(player, "Where should we build a shelter?");
                })
                .thenWaitUntil(() -> {
                    h.assertValueEqual(requests.size(), 1, "only the follow-up needs the model");
                    List<String> history = requests.getFirst().stream()
                            .filter(message -> message.role() == Role.ASSISTANT)
                            .map(Message::text)
                            .toList();
                    h.assertValueEqual(
                            history,
                            List.of(englishCome, englishFollow, englishStay, chineseFollow, chineseStay),
                            "the player's private history retains the confirmations in their reply languages");
                })
                .thenSucceed();
    }

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 200,
            environment = "friendai-gametest:plan_receipt_language")
    public void aCommittedLiveOrderUsesTheSameCompanionLineInChatAndLive(GameTestHelper h) throws IOException {
        GameTestSupport.platformAt(h, 76, 16);
        h.setBlock(7, 77, 4, Blocks.STONE);
        h.setBlock(8, 77, 4, Blocks.STONE);
        h.setBlock(9, 77, 4, Blocks.STONE);
        var owner = GameTestSupport.onlinePlayer(h, "plan-language", 2, 77, 2, true);
        var bystander = GameTestSupport.onlinePlayer(h, "plan-bystander", 3, 77, 3, true);
        useChineseClient(owner.player());
        var runtime = GameTestSupport.runtime(h);
        runtime.config().companion.language = "en";
        var companion = runtime.companions().summon(owner.player());
        companion.inventory().setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
        enableSpeech(h, owner);

        String json = """
                {"goal":"Mine three stone blocks","steps":[{"tool":"mine_blocks","args":"{\\"block\\":\\"stone\\",\\"count\\":3}"}]}
                """;
        var queueAdd = new ToolCall(
                "queued-stone", "queue_add", JsonParser.parseString(json).getAsJsonObject(), json, null);
        runtime.sessions()
                .setGatewayOverride(
                        owner.id(),
                        (system, messages, tools) -> CompletableFuture.completedFuture(
                                new LlmResponse("", List.of(queueAdd), StopReason.TOOL_USE, new Usage(0, 0))));
        var live = new ArrayList<LiveVoiceTurn.Result>();
        VoiceTranscriptHandler.handleDelegated(
                runtime, owner.player(), "Mine 3 stone.", new LiveVoiceTurn(List.of(), live::add));
        String key = "friendai.agent.plan_queued";
        String chinese = shippedText("zh_cn", key);
        String expected = shippedText("en_us", key);
        String name = companion.getName().getString();

        h.startSequence()
                .thenWaitUntil(() -> h.assertFalse(live.isEmpty(), "waiting for the committed order"))
                .thenExecute(() -> {
                    h.assertTrue(
                            companion.executionCoordinator().queue().plans().stream()
                                    .anyMatch(plan -> plan.goal().equals("Mine three stone blocks")),
                            "the actual queue_add tool committed the mining order");
                    h.assertFalse(
                            expected.toLowerCase(Locale.ROOT).matches(".*\\b(plan|queue|queued|report|progress)\\b.*"),
                            "the receipt uses everyday language");
                    Language previous = Language.getInstance();
                    Language.inject(new ConfirmationLanguage(previous, Map.of(key, chinese)));
                    try {
                        assertSpeech(h, owner);
                        assertChatText(h, owner, "<" + name + "> " + expected);
                        h.assertTrue(
                                bystander.drainSystemMessages().stream()
                                        .noneMatch(line -> line.getString().startsWith("<" + name + "> ")),
                                "the Live order's receipt stays private");
                    } finally {
                        Language.inject(previous);
                    }
                    h.assertValueEqual(live, List.of(new LiveVoiceTurn.Result(true, expected)), "the same Live reply");
                })
                .thenSucceed();
    }

    private static void useChineseClient(net.minecraft.server.level.ServerPlayer player) {
        var options = player.clientInformation();
        player.updateOptions(new ClientInformation(
                "zh_cn",
                options.viewDistance(),
                options.chatVisibility(),
                options.chatColors(),
                options.modelCustomisation(),
                options.mainHand(),
                options.textFilteringEnabled(),
                options.allowsListing(),
                options.particleStatus()));
    }

    private static final class ConfirmationLanguage extends Language {
        private final Language base;
        private final Map<String, String> lines;

        private ConfirmationLanguage(Language base, Map<String, String> lines) {
            this.base = base;
            this.lines = lines;
        }

        @Override
        public String getOrDefault(String key, String fallback) {
            return lines.getOrDefault(key, base.getOrDefault(key, fallback));
        }

        @Override
        public boolean has(String key) {
            return lines.containsKey(key) || base.has(key);
        }

        @Override
        public boolean isDefaultRightToLeft() {
            return base.isDefaultRightToLeft();
        }

        @Override
        public FormattedCharSequence getVisualOrder(FormattedText text) {
            return base.getVisualOrder(text);
        }
    }

    private static String shippedText(String locale, String key) throws IOException {
        var texts = new HashMap<String, String>();
        try (var stream = LocalOrderTests.class.getResourceAsStream("/assets/friendai/lang/" + locale + ".json")) {
            Language.loadFromJson(Objects.requireNonNull(stream), texts::put);
        }
        return Objects.requireNonNull(texts.get(key));
    }

    private static void enableSpeech(GameTestHelper h, GameTestSupport.OnlinePlayer owner) {
        var player = owner.player();
        ServerNetworkingImpl.getAddon(player.connection)
                .handle(new RegistrationPayload(
                        RegistrationPayload.REGISTER,
                        List.of(ProtocolHelloS2CPayload.TYPE.id(), ProtocolViewS2CPayload.TYPE.id())));
        var connections = GameTestSupport.runtime(h).protocolConnections();
        connections.join(player);
        h.assertTrue(
                connections.accept(
                        player,
                        ProtocolBootstrapCodec.encodeAccept(
                                new ProtocolAccept(ProtocolVersion.CURRENT, ProtocolCapabilities.friendai()))),
                "speech handshake");
    }

    private static void assertSpeech(GameTestHelper h, GameTestSupport.OnlinePlayer owner, String... expected) {
        var replies = new ArrayList<String>();
        for (Object packet : owner.channel().outboundMessages()) {
            if (packet instanceof ClientboundCustomPayloadPacket custom
                    && custom.payload() instanceof ProtocolViewS2CPayload view
                    && CompanionSpeechProtocolViewCodec.decode(view.data()) instanceof DecodeResult.Valid(var result)
                    && result.value().addressee().equals(owner.id())) {
                replies.add(result.value().text());
            }
        }
        h.assertValueEqual(replies, List.of(expected), "confirmation in the speech payload");
    }

    private static void assertChatText(GameTestHelper h, GameTestSupport.OnlinePlayer player, String expected) {
        List<String> messages =
                player.drainSystemMessages().stream().map(Component::getString).toList();
        h.assertTrue(messages.contains(expected), "expected " + expected + " in " + messages);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void ownerStopCancelsFreeTimeAndThePendingReply(GameTestHelper h) {
        var owner = online(h, "local-stop-pending", 71);
        var runtime = GameTestSupport.runtime(h);
        var companion = runtime.companions().summon(owner);
        var requested = new AtomicBoolean();
        var reply = new CompletableFuture<LlmResponse>();
        runtime.sessions().setGatewayOverride(owner.getUUID(), (system, messages, tools) -> {
            requested.set(true);
            return reply;
        });
        ChatRouter.onChat(runtime, owner, "@ stay");
        ChatRouter.onChat(runtime, owner, "@ why did you say stop?");
        h.assertValueEqual(currentTask(companion), "stay", "a question that mentions stop leaves the task running");
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(requested.get(), "the question reaches the model"))
                .thenExecute(() -> {
                    runtime.freeTime().start(owner.getUUID(), FreeTime.Origin.COMMAND, "", System.currentTimeMillis());
                    runtime.freeTime().awaitChoice(owner.getUUID());
                    h.assertTrue(
                            runtime.freeTime().state(owner.getUUID()).awaitingChoice(), "free time awaits a choice");
                    h.assertFalse(reply.isDone(), "the model is still answering");
                    ChatRouter.onChat(runtime, owner, "@ stop");
                    h.assertFalse(runtime.freeTime().state(owner.getUUID()).on(), "the owner's stop ends free time");
                    h.assertFalse("stay".equals(currentTask(companion)), "the owner's stop ends the task");
                    h.assertTrue(reply.isCancelled(), "the owner's stop cancels the pending model reply");
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void onlyTheOwnerStopEndsFreeTime(GameTestHelper h) {
        var owner = online(h, "local-stop-owner", 73);
        var guest = GameTestSupport.onlinePlayer(h, "local-stop-guest", 3, 73, 3, true)
                .player();
        var runtime = GameTestSupport.runtime(h);
        var companion = runtime.companions().summon(owner);
        offline(h, owner);
        ChatRouter.onChat(runtime, owner, "@ stay");
        runtime.freeTime().start(owner.getUUID(), FreeTime.Origin.COMMAND, "", System.currentTimeMillis());

        ChatRouter.onChat(runtime, guest, "@ stop");
        h.assertValueEqual(currentTask(companion), "stay", "a guest cannot stop the task");
        h.assertTrue(runtime.freeTime().state(owner.getUUID()).on(), "a guest cannot turn off free time");

        runtime.memory()
                .book(owner.getUUID())
                .setTrusted(guest.getUUID(), guest.getName().getString(), true, h.getTick());
        ChatRouter.onChat(runtime, guest, "@ stop");
        h.assertFalse("stay".equals(currentTask(companion)), "a trusted player can still stop the task");
        h.assertTrue(runtime.freeTime().state(owner.getUUID()).on(), "a trusted player's stop leaves free time on");
        runtime.sessions().freeTime().stop(owner.getUUID(), "test over");
        h.succeed();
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
