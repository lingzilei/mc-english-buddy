package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.conversation.NameColor;
import dev.friendai.foundation.social.Happening;
import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.speech.CompanionSpeechProtocolViewCodec;
import dev.friendai.protocol.speech.CompanionSpeechView;
import dev.friendai.server.agent.CompanionPerception;
import dev.friendai.server.agent.chat.CompanionSpeaker;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

public class SpeechTests {
    @GameTest(maxTicks = 100)
    public void speechUsesRealMoodAndRecentOwnerEvents(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        companion.setOwner(owner);
        var runtime = ServerRuntimeRegistry.getOrCreate(h.getLevel().getServer());
        var journal = runtime.memory().book(owner).journal(owner);
        var perception = new CompanionPerception(companion, () -> {
            throw new AssertionError("Speech fallback uses the sampled mood, not a fresh perception scan");
        });
        var caller = new Caller(owner, "Tester", AccessLevel.OWNER);
        h.assertValueEqual("FRIENDLY", perception.speechFallback(caller).name(), "no event");
        int tick = (int) h.getLevel().getGameTime();
        journal.add(new Happening(Happening.Kind.ADVANCEMENT, Happening.Importance.HIGH, tick, "award", "won"));
        h.assertValueEqual(SpeechEmotion.PROUD, perception.speechFallback(caller), "recent advancement");
        journal.add(new Happening(Happening.Kind.DEATH, Happening.Importance.HIGH, tick, "death", "died"));
        h.assertValueEqual(SpeechEmotion.SAD, perception.speechFallback(caller), "recent owner death");
        companion.setHealth(companion.getMaxHealth() / 4);
        h.succeedWhen(
                () -> h.assertValueEqual(SpeechEmotion.URGENT, perception.speechFallback(caller), "immediate danger"));
    }

    @GameTest(maxTicks = 100)
    public void speechWithoutAChannelStillWritesChat(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        UUID companionId = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
        CompanionSpeaker speaker = new CompanionSpeaker(
                h.getLevel().getServer(),
                player.getUUID(),
                () -> "Nova",
                () -> 400,
                thinking -> {},
                () -> companionId,
                () -> 16);
        speaker.say("Hello there", player.getUUID());
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void speechPayloadRoundTrips(GameTestHelper h) {
        UUID companionId = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
        UUID addressee = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
        CompanionSpeechView view = new CompanionSpeechView("Nova", "Hello there", addressee, companionId, 16);
        var decoded = CompanionSpeechProtocolViewCodec.decode(CompanionSpeechProtocolViewCodec.encode(view, 7));
        h.assertTrue(decoded instanceof DecodeResult.Valid<?>, "speech view should decode");
        var received = ((DecodeResult.Valid<ProtocolView<CompanionSpeechView>>) decoded).value();
        h.assertValueEqual(7L, received.requestId(), "correlation id");
        h.assertValueEqual("Nova", received.value().companion(), "companion");
        h.assertValueEqual("Hello there", received.value().text(), "text");
        h.assertValueEqual(addressee, received.value().addressee(), "addressee");
        h.assertValueEqual(companionId, received.value().companionId(), "companion id");
        h.assertValueEqual(16, received.value().audibleRange(), "range");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void chatLineColoursOnlyTheName(GameTestHelper h) {
        Component line = CompanionSpeaker.chatLine("Nova", "Hello there");
        h.assertValueEqual("<Nova> Hello there", line.getString(), "chat text");
        Component name = line.getSiblings().get(0);
        h.assertValueEqual(NameColor.rgb("Nova"), name.getStyle().getColor().getValue(), "name colour");
        h.assertTrue(
                line.getSiblings().get(1).getStyle().getColor() == null,
                "the reply itself must keep the default colour");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void renamingTheCompanionRecoloursItsNameTag(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.applyName("Nova");
        h.assertTrue(companion.getCustomName() != null, "name tag is missing");
        h.assertValueEqual(
                NameColor.rgb("Nova"),
                companion.getCustomName().getStyle().getColor().getValue(),
                "name tag colour");
        companion.applyName("Ember");
        h.assertValueEqual(
                NameColor.rgb("Ember"),
                companion.getCustomName().getStyle().getColor().getValue(),
                "name tag colour after a rename");
        h.succeed();
    }
}
