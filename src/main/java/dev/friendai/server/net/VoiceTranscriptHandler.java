package dev.friendai.server.net;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LiveVoiceTurn;
import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.features.speech.VoiceTranscript;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.speech.SpeechAcknowledgement;
import dev.friendai.protocol.speech.SpeechAcknowledgementProtocolViewCodec;
import dev.friendai.server.agent.chat.CompanionRouting;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server side of voice input: validates the transcript, hands it to the companion that should hear it and tells the
 * speaker what happened to it. Every admitted transcript gets exactly one acknowledgement carrying its request id, so
 * a silent HUD can never stand for an ignored command.
 */
public final class VoiceTranscriptHandler {

    private VoiceTranscriptHandler() {}

    public static void handle(AuthenticatedRequestContext context, String text) {
        ServerPlayer player = context.player();
        ServerRuntime runtime = context.runtime();
        var server = player.level().getServer();
        if (server != null && !server.isSameThread()) {
            // Network threads call this directly; all world and memory access belongs to the server thread.
            server.execute(() -> handle(context, text));
            return;
        }
        handle(runtime, player, text, null, outcome -> acknowledge(context, outcome));
    }

    /** Entry for the local integrated-server adapter, after it has resolved the connected owner on this thread. */
    public static void handleDelegated(ServerRuntime runtime, ServerPlayer player, String text, LiveVoiceTurn turn) {
        if (runtime.server() != player.level().getServer() || !runtime.server().isSameThread()) {
            throw new IllegalStateException("Live voice must reach the current game on its server thread.");
        }
        var sanitized = new LiveVoiceTurn(
                turn.context(),
                result -> turn.respond(new LiveVoiceTurn.Result(
                        result.succeeded(), runtime.sessions().redactor().apply(result.text()))));
        handle(runtime, player, text, sanitized, outcome -> {
            String key = refusalKey(outcome);
            if (key != null) sanitized.fail(Component.translatable(key).getString());
        });
    }

    /** The line a refused transcript shows, or null when the transcript was accepted. */
    private static String refusalKey(SpeechAcknowledgement.Outcome outcome) {
        return switch (outcome) {
            case ACCEPTED -> null;
            case TOO_LONG -> "friendai.voice.error.too_long";
            case RATE_LIMITED -> "friendai.voice.error.rate_limited";
            case NO_COMPANION -> "friendai.voice.need_companion";
            case TOO_FAR -> "friendai.companion.too_far";
            case RESPAWNING -> "friendai.companion.respawning";
        };
    }

    private static void handle(
            ServerRuntime runtime,
            ServerPlayer player,
            String text,
            LiveVoiceTurn live,
            Consumer<SpeechAcknowledgement.Outcome> acknowledge) {
        if (text == null || text.isBlank()) {
            if (live != null)
                live.fail(Component.translatable("friendai.voice.error.empty").getString());
            return;
        }
        String clean = VoiceTranscript.normalize(text);
        if (VoiceTranscript.wireBytes(clean) > VoiceTranscript.MAX_WIRE_BYTES) {
            acknowledge.accept(SpeechAcknowledgement.Outcome.TOO_LONG);
            return;
        }
        boolean ownNear = CompanionRouting.ownWithinHearing(runtime, player);
        // A yes/no answer to a pending trust request is handled before the line reaches any companion,
        // but only when the companion is close enough to have heard it.
        if (ownNear && runtime.trust().answer(player, clean)) {
            acknowledge.accept(SpeechAcknowledgement.Outcome.ACCEPTED);
            if (live != null) live.answer("The game handled that confirmation in the chat window.");
            return;
        }
        if (!runtime.protocolConnections().voiceLimiter().tryAcquire(player.getUUID())) {
            acknowledge.accept(SpeechAcknowledgement.Outcome.RATE_LIMITED);
            return;
        }
        Optional<UUID> owner = live == null
                ? CompanionRouting.route(runtime, player)
                : Optional.of(player.getUUID()).filter(ignored -> CompanionRouting.ownCanHear(runtime, player));
        if (owner.isEmpty()) {
            SpeechAcknowledgement.Outcome refused;
            if (CompanionRouting.hasOwnCompanion(runtime, player)) refused = SpeechAcknowledgement.Outcome.TOO_FAR;
            else if (runtime.companions().awaitingRespawn(player.getUUID()))
                refused = SpeechAcknowledgement.Outcome.RESPAWNING;
            else refused = SpeechAcknowledgement.Outcome.NO_COMPANION;
            acknowledge.accept(refused);
            player.sendSystemMessage(Component.translatable(refusalKey(refused)));
            return;
        }
        // Accepted before the turn is delivered: the confirmation must not wait for a model reply.
        acknowledge.accept(SpeechAcknowledgement.Outcome.ACCEPTED);
        String name = player.getName().getString();
        // Push-to-talk is private: the transcript line and the reply stay with the player who spoke.
        player.sendSystemMessage(Component.translatable("friendai.voice.chat_line", name, clean), false);
        CompanionRouting.deliver(
                runtime, player, owner.get(), clean, BrainEvent.Source.VOICE, AudienceOrigin.of(true), live);
    }

    private static void acknowledge(AuthenticatedRequestContext context, SpeechAcknowledgement.Outcome outcome) {
        byte[] frame =
                SpeechAcknowledgementProtocolViewCodec.encode(new SpeechAcknowledgement(outcome), context.requestId());
        context.runtime().protocolConnections().sendView(context.player(), ProtocolFamily.SPEECH, frame);
    }
}
