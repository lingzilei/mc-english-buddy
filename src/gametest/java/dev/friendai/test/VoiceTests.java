package dev.friendai.test;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.LiveVoiceTurn;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolAccept;
import dev.friendai.protocol.ProtocolBootstrapCodec;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.ProtocolVersion;
import dev.friendai.protocol.speech.CompanionSpeechProtocolViewCodec;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.net.VoiceTranscriptHandler;
import dev.friendai.transport.payload.ProtocolHelloS2CPayload;
import dev.friendai.transport.payload.ProtocolViewS2CPayload;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.impl.networking.RegistrationPayload;
import net.fabricmc.fabric.impl.networking.server.ServerNetworkingImpl;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public class VoiceTests {
    private static final class Recorder implements LlmGateway {
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());
        LlmResponse beforeReply;
        LlmException failure;
        String reply = "ok";

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            if (failure != null) return CompletableFuture.failedFuture(failure);
            LlmResponse next = beforeReply;
            beforeReply = null;
            return CompletableFuture.completedFuture(
                    next != null ? next : new LlmResponse(reply, List.of(), StopReason.END, new Usage(0, 0)));
        }
    }

    private static Recorder setUp(GameTestHelper h, ServerPlayer player) {
        var server = h.getLevel().getServer();
        Recorder recorder = new Recorder();
        GameTestSupport.runtime(server).sessions().setGatewayOverride(player.getUUID(), recorder);
        CompanionManager.get(server).summon(player);
        return recorder;
    }

    @GameTest(maxTicks = 100, environment = "friendai-gametest:owner_voice_range")
    public void ownerVoiceCarriesAcrossEightyBlocks(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.hearingRadius = 200;
        runtime.applyConfig(config);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        Recorder recorder = setUp(h, owner);
        owner.setPos(owner.getX(), owner.getY() + 80, owner.getZ());
        TestMenuRequests.voice(owner, "hello from up here");
        h.succeedWhen(() -> h.assertTrue(
                recorder.requests.stream()
                        .anyMatch(request -> request.getLast().text().contains("hello from up here")),
                "the companion did not hear the distant owner"));
    }

    @GameTest(maxTicks = 100)
    public void voiceTranscriptReachesBrain(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        Recorder recorder = setUp(h, player);
        TestMenuRequests.voice(player, "Why did you stop?");
        String expected = "[" + player.getName().getString() + " (owner), by voice]: Why did you stop?";
        h.succeedWhen(() -> {
            h.assertTrue(!recorder.requests.isEmpty(), "no LLM request yet");
            List<Message> first = recorder.requests.get(0);
            h.assertTrue(
                    first.get(first.size() - 1).text().equals(expected),
                    "message was " + first.get(first.size() - 1).text());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 150)
    public void liveDelegationUsesTheOwnersVoiceHistoryAndLeavesSpeechToTheBrowser(GameTestHelper h) {
        GameTestSupport.platformAt(h, 83, 16);
        var requester = GameTestSupport.onlinePlayer(h, "voice-live-owner", 2, 84, 2);
        ServerPlayer player = requester.player();
        var runtime = GameTestSupport.runtime(h);
        var recorder = setUp(h, player);
        var companion = runtime.companions().find(player.getUUID()).orElseThrow();
        enableSpeech(h, player);
        var nativeReply = new ArrayList<LiveVoiceTurn.Result>();

        VoiceTranscriptHandler.handleDelegated(
                runtime,
                player,
                "Please stay here.",
                new LiveVoiceTurn(List.of(new LiveVoiceTurn.Line("user", "Stop.")), nativeReply::add));

        h.assertValueEqual(currentTask(companion), "stay", "only the current words control native movement");
        h.assertTrue(recorder.requests.isEmpty(), "the live order should use the same native shortcut as push-to-talk");
        h.assertValueEqual(nativeReply, List.of(new LiveVoiceTurn.Result(true, "Staying here.")), "native reply");
        assertNoDelegatedSpeech(h, requester);
        h.assertTrue(
                requester.drainSystemMessages().stream()
                        .anyMatch(line -> line.getString().contains("stay")),
                "chat");

        runtime.protocolConnections().voiceLimiter().forget(player.getUUID());
        var brainReply = new ArrayList<LiveVoiceTurn.Result>();
        companion.inventory().setItem(0, new ItemStack(Items.COAL, 2));
        recorder.reply = "I have two pieces of coal.";
        recorder.beforeReply = new LlmResponse(
                "My pack is right here.",
                List.of(new ToolCall("live-inventory", "get_inventory", new JsonObject(), "{}", null)),
                StopReason.TOOL_USE,
                new Usage(0, 0));
        VoiceTranscriptHandler.handleDelegated(
                runtime,
                player,
                "Could you check what you are carrying?",
                new LiveVoiceTurn(List.of(new LiveVoiceTurn.Line("assistant", "This is the cave.")), brainReply::add));
        h.startSequence()
                .thenWaitUntil(() -> h.assertFalse(brainReply.isEmpty(), "waiting for the delegated model answer"))
                .thenExecute(() -> {
                    h.assertValueEqual(
                            brainReply, List.of(new LiveVoiceTurn.Result(true, recorder.reply)), "brain reply");
                    h.assertValueEqual(recorder.requests.size(), 2, "the model reads the result before answering");
                    var messages = recorder.requests.getFirst();
                    h.assertTrue(messages.getFirst().text().endsWith(": Please stay here."), "native voice history");
                    h.assertValueEqual(
                            messages.get(1).text(), "Staying here.", "native reply in the shared private history");
                    h.assertTrue(messages.getLast().text().contains("This is the cave."), "recent live context");
                    h.assertTrue(
                            messages.getLast().text().endsWith(": Could you check what you are carrying?"),
                            "original words");
                    h.assertTrue(
                            recorder.requests.getLast().stream()
                                    .anyMatch(message -> message.role() == Role.TOOL
                                            && "get_inventory".equals(message.toolName())
                                            && message.text().contains("coal")),
                            "the final answer has the actual inventory tool output");
                    assertNoDelegatedSpeech(h, requester);
                    h.assertTrue(
                            requester.drainSystemMessages().stream()
                                    .anyMatch(line -> line.getString().endsWith("> " + recorder.reply)),
                            "model reply remains in game chat");
                })
                .thenSucceed();
    }

    private static void assertNoDelegatedSpeech(GameTestHelper h, GameTestSupport.OnlinePlayer requester) {
        var outbound = requester.channel().outboundMessages();
        h.assertTrue(
                outbound.stream()
                        .noneMatch(packet -> packet instanceof ClientboundCustomPayloadPacket custom
                                && custom.payload() instanceof ProtocolViewS2CPayload view
                                && (CompanionSpeechProtocolViewCodec.decode(view.data())
                                                instanceof DecodeResult.Valid<?>
                                        || CompanionSpeechProtocolViewCodec.decodeStream(view.data())
                                                instanceof DecodeResult.Valid<?>)),
                "the delegated reply must not also be sent to in-game speech");
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void aSilentDelegatedQuestionStillGetsAPrivateAnswer(GameTestHelper h) {
        GameTestSupport.platformAt(h, 85, 16);
        var requester = GameTestSupport.onlinePlayer(h, "voice-reply-owner", 2, 86, 2);
        var bystander = GameTestSupport.onlinePlayer(h, "voice-reply-guest", 3, 86, 2);
        var player = requester.player();
        var recorder = setUp(h, player);
        enableSpeech(h, player);
        recorder.beforeReply = new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0));
        recorder.reply = "I can wait inside with you.";
        var replies = new ArrayList<LiveVoiceTurn.Result>();

        VoiceTranscriptHandler.handleDelegated(
                GameTestSupport.runtime(h), player, "你不进来吗？外面很危险。", new LiveVoiceTurn(List.of(), replies::add));

        h.succeedWhen(() -> {
            h.assertValueEqual(replies, List.of(new LiveVoiceTurn.Result(true, recorder.reply)), "Live answer");
            h.assertValueEqual(recorder.requests.size(), 2, "one reply request after silence");
            h.assertTrue(
                    requester.drainSystemMessages().stream()
                            .anyMatch(line -> line.getString().endsWith("> " + recorder.reply)),
                    "owner chat");
            h.assertTrue(
                    bystander.drainSystemMessages().stream()
                            .noneMatch(line -> line.getString().contains(recorder.reply)),
                    "the private answer did not reach the bystander");
            assertNoDelegatedSpeech(h, requester);
        });
    }

    @GameTest(
            structure = GameTestArenas.ARENA_16,
            maxTicks = 150,
            environment = "friendai-gametest:voice_provider_failure")
    public void aRejectedProviderRequestSoundsLikeTheCompanionOnBothVoicePaths(GameTestHelper h) {
        GameTestSupport.platformAt(h, 87, 16);
        var requester = GameTestSupport.onlinePlayer(h, "voice-failed-owner", 2, 88, 2);
        var player = requester.player();
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.brain.cooldownMs = 0;
        runtime.applyConfig(config);
        var recorder = setUp(h, player);
        enableSpeech(h, player);
        String diagnostic = "HTTP 400: Invalid signature";
        recorder.failure = new LlmException(LlmErrorKind.BAD_REQUEST, diagnostic, 400);
        String expected =
                Component.translatable("friendai.agent.reply_unavailable").getString();
        String spoken = "Sorry, I didn't catch that. Say it again?";
        var live = new ArrayList<LiveVoiceTurn.Result>();

        TestMenuRequests.voice(player, "How are you?");

        h.startSequence()
                .thenWaitUntil(() -> {
                    h.assertTrue(
                            requester.channel().outboundMessages().stream()
                                    .anyMatch(packet -> packet instanceof ClientboundCustomPayloadPacket custom
                                            && custom.payload() instanceof ProtocolViewS2CPayload view
                                            && CompanionSpeechProtocolViewCodec.decode(view.data())
                                                    instanceof DecodeResult.Valid<?>),
                            "waiting for the companion's failure reply");
                })
                .thenExecute(() -> {
                    assertFriendlyFailureInChat(h, requester, expected, diagnostic);
                    h.assertValueEqual(drainSpeech(requester), List.of(spoken), "one in-game reply");
                    player.setNoGravity(true);
                    player.setPos(player.getX(), player.getY() + 300, player.getZ());
                    runtime.protocolConnections().voiceLimiter().forget(player.getUUID());
                    VoiceTranscriptHandler.handleDelegated(
                            runtime, player, "How are you today?", new LiveVoiceTurn(List.of(), live::add));
                })
                .thenWaitUntil(() -> h.assertFalse(live.isEmpty(), "waiting for the delegated failure reply"))
                .thenExecute(() -> {
                    h.assertValueEqual(recorder.requests.size(), 2, "both requests reached the provider");
                    h.assertValueEqual(live, List.of(new LiveVoiceTurn.Result(false, spoken)), "browser reply");
                    assertFriendlyFailureInChat(h, requester, expected, diagnostic);
                    assertNoDelegatedSpeech(h, requester);
                })
                .thenSucceed();
    }

    private static void assertFriendlyFailureInChat(
            GameTestHelper h, GameTestSupport.OnlinePlayer requester, String expected, String diagnostic) {
        var chat = requester.channel().outboundMessages().stream()
                .filter(net.minecraft.network.protocol.game.ClientboundSystemChatPacket.class::isInstance)
                .map(net.minecraft.network.protocol.game.ClientboundSystemChatPacket.class::cast)
                .map(packet -> packet.content().getString())
                .toList();
        h.assertValueEqual(
                chat.stream()
                        .filter(line -> line.startsWith("<") && line.endsWith("> " + expected))
                        .count(),
                1L,
                "one companion chat reply");
        h.assertTrue(chat.stream().noneMatch(line -> line.contains(diagnostic)), "provider detail is private to logs");
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aSpokenStopOrderRunsWithoutAModel(GameTestHelper h) {
        var owner = online(h, "voice-stop", 71);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        Recorder recorder = new Recorder();
        GameTestSupport.runtime(h).sessions().setGatewayOverride(owner.getUUID(), recorder);
        ChatRouter.onChat(GameTestSupport.runtime(h), owner, "@ stay");
        h.assertValueEqual(currentTask(companion), "stay", "the chat order starts the stay");
        TestMenuRequests.voice(owner, "стоп");
        h.assertTrue(!"stay".equals(currentTask(companion)), "the spoken stop must end the stay");
        h.runAfterDelay(10, () -> {
            h.assertTrue(recorder.requests.isEmpty(), "the spoken order must not reach the model");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aSpokenQuestionStaysConversation(GameTestHelper h) {
        var owner = online(h, "voice-question", 73);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        Recorder recorder = new Recorder();
        GameTestSupport.runtime(h).sessions().setGatewayOverride(owner.getUUID(), recorder);
        TestMenuRequests.voice(owner, "why did you stop?");
        h.succeedWhen(() -> h.assertTrue(!recorder.requests.isEmpty(), "a near-miss question never reached the model"));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aGuestsSpokenOrderIsRefused(GameTestHelper h) {
        GameTestSupport.platformAt(h, 75, 16);
        var owner = GameTestSupport.onlinePlayer(h, "voice-owner", 2, 75, 2, true);
        var guest = GameTestSupport.onlinePlayer(h, "voice-guest", 3, 75, 3, true);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner.player());
        Recorder recorder = new Recorder();
        GameTestSupport.runtime(h).sessions().setGatewayOverride(owner.player().getUUID(), recorder);
        TestMenuRequests.voice(guest.player(), "остановись");
        h.assertTrue(
                companion.executionCoordinator().current().isEmpty(), "a guest's spoken order must not start work");
        h.assertTrue(
                guest.drainSystemMessages().stream()
                        .anyMatch(message -> message.getString().contains("access")),
                "a guest must be told they have no access");
        h.succeed();
    }

    private static ServerPlayer online(GameTestHelper h, String name, int y) {
        GameTestSupport.platformAt(h, y - 1, 16);
        return GameTestSupport.onlinePlayer(h, name, 2, y, 2, true).player();
    }

    private static String currentTask(CompanionEntity companion) {
        return companion
                .executionCoordinator()
                .current()
                .map(task -> task.type())
                .orElse("");
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100, environment = "friendai-gametest:owner_voice_range")
    public void exactVoiceOrderStartsTheRealTaskWithoutAModelAndRemainsInTheNextTurn(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.chat.hearingRadius = 256;
        runtime.applyConfig(config);
        GameTestSupport.platformAt(h, 70, 16);
        var requester = GameTestSupport.onlinePlayer(h, "voice-local-stay", 2, 71, 2);
        ServerPlayer player = requester.player();
        Recorder recorder = setUp(h, player);
        var companion = CompanionManager.get(h.getLevel().getServer())
                .find(player.getUUID())
                .orElseThrow();
        enableSpeech(h, player);

        TestMenuRequests.voice(player, "Please stay here.");

        h.assertValueEqual(
                drainSpeech(requester), List.of("Staying here."), "spoken acknowledgement at 256 input range");
        h.assertValueEqual(
                companion
                        .executionCoordinator()
                        .current()
                        .map(task -> task.type())
                        .orElse(""),
                "stay",
                "native stay");
        h.assertTrue(recorder.requests.isEmpty(), "the voice order must not make a provider request");

        // These are separate push-to-talk presses, not a test of the real voice rate limit.
        GameTestSupport.runtime(h).protocolConnections().voiceLimiter().forget(player.getUUID());
        TestMenuRequests.voice(player, "Why are you waiting here?");

        h.succeedWhen(() -> {
            h.assertValueEqual(recorder.requests.size(), 1, "only the follow-up asks a model");
            List<Message> history = recorder.requests.getFirst();
            h.assertTrue(
                    history.getFirst().role() == Role.USER
                            && history.getFirst().text().endsWith(": Please stay here."),
                    "local order is absent from the next turn");
            h.assertValueEqual(
                    history.get(1).text(), "Staying here.", "the confirmed local outcome remains in history");
            h.assertTrue(
                    history.get(1).toolCalls().isEmpty(), "an already executed order must not be a provider tool call");
            h.assertTrue(
                    history.getLast().text().endsWith(": Why are you waiting here?"),
                    "follow-up is not the current turn");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 150)
    public void aCompletedLocalWalkDoesNotCallTheModelToNarrateIt(GameTestHelper h) {
        GameTestSupport.platformAt(h, 72, 16);
        ServerPlayer player =
                GameTestSupport.onlinePlayer(h, "voice-local-come", 2, 73, 2).player();
        Recorder recorder = setUp(h, player);
        var companion = CompanionManager.get(h.getLevel().getServer())
                .find(player.getUUID())
                .orElseThrow();

        TestMenuRequests.voice(player, "Come here, please.");

        h.assertValueEqual(companion.executionCoordinator().currentToolName(), "go_to", "native go-to task");
        // The fixture starts close to its owner, so there is no obstacle or route complexity to wait for.
        h.succeedWhen(() -> {
            h.assertTrue(!companion.executionCoordinator().currentToolName().equals("go_to"), "walk still active");
            h.assertTrue(recorder.requests.isEmpty(), "the local walk's start and completion cost no provider call");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 350)
    public void failedVoiceOrderSpeaksOnceAndTheFollowUpKnowsItFailed(GameTestHelper h) {
        GameTestSupport.platformAt(h, 74, 16);
        var requester = GameTestSupport.onlinePlayer(h, "voice-local-blocked", 12, 75, 2);
        ServerPlayer player = requester.player();
        Recorder recorder = setUp(h, player);
        var companion = CompanionManager.get(h.getLevel().getServer())
                .find(player.getUUID())
                .orElseThrow();
        var trapped = h.absoluteVec(new Vec3(2.5, 75, 2.5));
        companion.teleportTo(trapped.x, trapped.y, trapped.z);
        for (int x = 1; x <= 3; x++) {
            for (int z = 1; z <= 3; z++) {
                for (int y = 75; y <= 77; y++) {
                    if (x != 2 || z != 2 || y == 77) h.setBlock(x, y, z, Blocks.BEDROCK);
                }
            }
        }
        enableSpeech(h, player);

        TestMenuRequests.voice(player, "Come here.");
        h.assertValueEqual(drainSpeech(requester), List.of("Coming to you."), "native start speech");
        var failureSpeech = new ArrayList<String>();
        h.startSequence()
                .thenWaitUntil(() -> h.assertFalse(
                        companion.executionCoordinator().currentToolName().equals("go_to"), "walk still active"))
                .thenWaitUntil(() -> {
                    failureSpeech.addAll(drainSpeech(requester));
                    h.assertFalse(failureSpeech.isEmpty(), "the requester has not received its failure speech");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    h.assertTrue(recorder.requests.isEmpty(), "failure alone must not call the model");
                    failureSpeech.addAll(drainSpeech(requester));
                    h.assertValueEqual(
                            failureSpeech, List.of("I couldn't finish that move."), "one private failure reply");
                    sayAgain(h, player, "Why couldn't you get here?");
                })
                .thenWaitUntil(() -> {
                    h.assertValueEqual(recorder.requests.size(), 1, "only the follow-up needs a model");
                    h.assertTrue(
                            recorder.requests.getFirst().stream()
                                    .anyMatch(message -> message.text().contains("local go_to order failed")),
                            "the follow-up must see the failed movement rather than an apparent success");
                })
                .thenSucceed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void replacementAndStopEachAcknowledgeOnceAndKeepBothOutcomes(GameTestHelper h) {
        GameTestSupport.platformAt(h, 78, 16);
        var requester = GameTestSupport.onlinePlayer(h, "voice-local-replace", 2, 79, 2);
        ServerPlayer player = requester.player();
        Recorder recorder = setUp(h, player);
        enableSpeech(h, player);

        TestMenuRequests.voice(player, "Stay here.");
        sayAgain(h, player, "Come here.");
        sayAgain(h, player, "Stop.");
        h.assertValueEqual(
                drainSpeech(requester), List.of("Staying here.", "Coming to you.", "Stopped."), "one reply per order");
        h.assertTrue(recorder.requests.isEmpty(), "native cancellations must not open model turns");
        sayAgain(h, player, "Why did you stop moving?");

        h.succeedWhen(() -> {
            h.assertValueEqual(recorder.requests.size(), 1, "only the follow-up needs a model");
            List<String> text =
                    recorder.requests.getFirst().stream().map(Message::text).toList();
            h.assertTrue(text.stream().anyMatch(line -> line.contains("local stay order cancelled")), "replaced stay");
            h.assertTrue(text.stream().anyMatch(line -> line.contains("local go_to order cancelled")), "stopped walk");
        });
    }

    private static void sayAgain(GameTestHelper h, ServerPlayer player, String text) {
        GameTestSupport.runtime(h).protocolConnections().voiceLimiter().forget(player.getUUID());
        TestMenuRequests.voice(player, text);
    }

    private static void enableSpeech(GameTestHelper h, ServerPlayer player) {
        // The embedded fixture advertises the same receive channels and answers the same hello as a modded client.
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

    private static List<String> drainSpeech(GameTestSupport.OnlinePlayer player) {
        var texts = new ArrayList<String>();
        Object packet;
        while ((packet = player.channel().outboundMessages().poll()) != null) {
            if (packet instanceof ClientboundCustomPayloadPacket custom
                    && custom.payload() instanceof ProtocolViewS2CPayload view
                    && CompanionSpeechProtocolViewCodec.decode(view.data()) instanceof DecodeResult.Valid(var result)
                    && result.value().addressee().equals(player.id())) {
                texts.add(result.value().text());
            }
        }
        return texts;
    }

    @GameTest(maxTicks = 100)
    public void foreignThreadTrustAnswerIsDeferred(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        // Only a companion close enough to hear the answer may consume it; without one the line
        // becomes an ordinary guest message to whichever companion is nearby.
        setUp(h, player);
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        UUID target = UUID.randomUUID();
        state.trust().request(player, target, "Bob", true);
        Thread caller = new Thread(() -> TestMenuRequests.voice(player, "yes"), "voice-test-caller");
        caller.start();
        try {
            caller.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
        h.assertTrue(
                !state.memory().book(player.getUUID()).isTrusted(target),
                "the trust answer was applied on the calling thread");
        h.succeedWhen(() -> h.assertTrue(
                state.memory().book(player.getUUID()).isTrusted(target),
                "the trust answer never reached the server thread"));
    }

    @GameTest(maxTicks = 100)
    public void rateLimitedSecondMessageIgnored(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        Recorder recorder = setUp(h, player);
        // Plain chat: a planning line would add planner requests of its own and the count would stop measuring the
        // throttle.
        TestMenuRequests.voice(player, "hello");
        TestMenuRequests.voice(player, "again");
        h.runAfterDelay(20, () -> {
            h.assertTrue(recorder.requests.size() == 1, "requests: " + recorder.requests.size());
            h.succeed();
        });
    }

    @GameTest(maxTicks = 100)
    public void emptyAndOversizedTranscriptsAreIgnored(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        Recorder recorder = setUp(h, player);
        TestMenuRequests.voice(player, "   ");
        TestMenuRequests.voice(player, "x".repeat(501));
        h.runAfterDelay(10, () -> {
            h.assertTrue(recorder.requests.isEmpty(), "nothing should have reached the brain");
            h.succeed();
        });
    }

    @GameTest
    public void ownerPrivateReplyAtOneHundredBlocksCarriesAudibleSpeech(GameTestHelper h) {
        var receiver = GameTestSupport.onlinePlayer(h, "voice-private-far", 2, 75, 2);
        var owner = receiver.player();
        var server = h.getLevel().getServer();
        var companion = CompanionManager.get(server).summon(owner);
        enableSpeech(h, owner);
        owner.setPos(companion.getX(), companion.getY() + 100, companion.getZ());
        var speaker = new dev.friendai.server.agent.chat.CompanionSpeaker(
                server, owner.getUUID(), () -> "Max", () -> 100, ignored -> {}, companion::getUUID, () -> 64);
        speaker.say("Can you hear me?", dev.friendai.foundation.conversation.Audience.PRIVATE, owner.getUUID());
        speaker.say("Public answer.", dev.friendai.foundation.conversation.Audience.PUBLIC, owner.getUUID());
        speaker.say("Nearby only.", dev.friendai.foundation.conversation.Audience.NEARBY, owner.getUUID());

        var spoken = new ArrayList<dev.friendai.protocol.speech.CompanionSpeechView>();
        Object packet;
        while ((packet = receiver.channel().outboundMessages().poll()) != null) {
            if (packet instanceof ClientboundCustomPayloadPacket custom
                    && custom.payload() instanceof ProtocolViewS2CPayload view
                    && CompanionSpeechProtocolViewCodec.decode(view.data()) instanceof DecodeResult.Valid(var result)) {
                spoken.add(result.value());
            }
        }
        h.assertValueEqual(
                spoken.stream().map(reply -> reply.text()).toList(),
                List.of("Can you hear me?", "Public answer."),
                "only addressed owner replies travel beyond the nearby range");
        h.assertTrue(
                spoken.stream().allMatch(reply -> reply.privateOwner()), "both packets select direct-owner playback");
        var reply = spoken.getFirst();
        var mix = dev.friendai.features.speech.SpatialAudio.mix(
                owner.getX(),
                owner.getY(),
                owner.getZ(),
                0,
                companion.getX(),
                companion.getY(),
                companion.getZ(),
                reply.audibleRange(),
                reply.privateOwner()
                        ? dev.friendai.infrastructure.config.ClientConfig.defaults().voice.tts.spatialMinVolume
                        : 0.0);
        h.assertValueEqual(mix.level(), 1d, "the private reply is audible at 100 blocks");
        h.assertValueEqual(reply.text(), "Can you hear me?", "the owner's reply");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aSpokenStopInterruptsFreeTimeDuringTheModelChoice(GameTestHelper h) {
        var runtime = GameTestSupport.runtime(h);
        var player = online(h, "voice-stop-choice", 79);
        var owner = player.getUUID();
        var companion = runtime.companions().summon(player);
        ChatRouter.onChat(runtime, player, "@ stay");
        h.assertValueEqual(currentTask(companion), "stay", "an owner task is running");
        runtime.freeTime()
                .start(owner, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "", System.currentTimeMillis());
        runtime.freeTime().awaitChoice(owner);
        h.assertTrue(runtime.freeTime().state(owner).awaitingChoice(), "awaiting a director response");
        var response = new CompletableFuture<LlmResponse>();
        var requested = new java.util.concurrent.atomic.AtomicBoolean();
        runtime.sessions().setGatewayOverride(owner, (system, messages, tools) -> {
            requested.set(true);
            return response;
        });
        runtime.sessions()
                .post(
                        owner,
                        new dev.friendai.agent.turn.BrainEvent.FreeTimeShift(
                                List.of("choose a safe activity"), "", List.of(), List.of(), ""));
        h.startSequence()
                .thenWaitUntil(() -> h.assertTrue(requested.get(), "the model request is in flight"))
                .thenExecute(() -> {
                    h.assertTrue(requested.get(), "the director has dispatched the provider request");
                    TestMenuRequests.voice(player, "стоп");
                    h.assertTrue(!runtime.freeTime().state(owner).on(), "stop ends free time immediately");
                    h.assertTrue(!"stay".equals(currentTask(companion)), "stop cancels the current task");
                    h.assertTrue(response.isCancelled(), "stop cancels the director's provider request");
                })
                .thenSucceed();
    }
}
