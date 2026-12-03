package dev.friendai.server.agent.chat;

import dev.friendai.agent.chat.LocalOrders;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LiveVoiceTurn;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.conversation.*;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.agent.perception.OwnerFocusBuilder;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/** Minecraft glue for {@link CompanionPicker}: collects candidates and delivers the message. */
public final class CompanionRouting {
    private CompanionRouting() {}

    /** The owner of the companion that should hear the sender, if any. */
    public static Optional<UUID> route(ServerRuntime runtime, ServerPlayer sender) {
        if (runtime.config().chat.ownerRemote && hasOwnCompanion(runtime, sender)) {
            return Optional.of(sender.getUUID());
        }
        return routeNearby(runtime, sender);
    }

    static Optional<UUID> routeNearby(ServerRuntime runtime, ServerPlayer sender) {
        ServerConfig cfg = runtime.config();
        List<CompanionPicker.Candidate> candidates = new ArrayList<>();
        for (CompanionEntity companion : runtime.companions().all()) {
            UUID owner = companion.ownerUuid();
            if (owner == null || !companion.isAlive()) {
                continue;
            }
            boolean sameDimension = companion.level() == sender.level();
            double distance = companion.position().distanceTo(sender.position());
            boolean ownerOnline = runtime.server().getPlayerList().getPlayer(owner) != null;
            candidates.add(new CompanionPicker.Candidate(owner, sameDimension, distance, ownerOnline));
        }
        return CompanionPicker.pick(sender.getUUID(), candidates, cfg.chat.hearingRadius, cfg.chat.guestsEnabled);
    }

    /** Whether the sender can address their own loaded companion on the chosen channel. */
    public static boolean ownCanHear(ServerRuntime runtime, ServerPlayer sender) {
        return runtime.config().chat.ownerRemote ? hasOwnCompanion(runtime, sender) : ownWithinHearing(runtime, sender);
    }

    public static boolean hasOwnCompanion(ServerRuntime runtime, ServerPlayer sender) {
        return runtime.companions()
                .find(sender.getUUID())
                .filter(CompanionEntity::isAlive)
                .isPresent();
    }

    /** Physical earshot remains the admission rule for trust confirmations. */
    public static boolean ownWithinHearing(ServerRuntime runtime, ServerPlayer sender) {
        ServerConfig cfg = runtime.config();
        return runtime.companions()
                .find(sender.getUUID())
                .filter(companion -> companion.isAlive() && companion.level() == sender.level())
                .map(companion -> companion.position().distanceTo(sender.position()) <= cfg.chat.hearingRadius)
                .orElse(false);
    }

    /** Notes the speaker and dispatches one local order or one brain event. */
    public static void deliver(
            ServerRuntime runtime, ServerPlayer sender, UUID owner, String text, BrainEvent.Source source) {
        deliver(runtime, sender, owner, text, source, AudienceOrigin.of(source == BrainEvent.Source.VOICE));
    }

    /** Remembers the sender's line and posts it with the audience its input channel asks for. */
    public static void deliver(
            ServerRuntime runtime,
            ServerPlayer sender,
            UUID owner,
            String text,
            BrainEvent.Source source,
            Audience audience) {
        deliver(runtime, sender, owner, text, source, audience, null);
    }

    public static void deliver(
            ServerRuntime runtime,
            ServerPlayer sender,
            UUID owner,
            String text,
            BrainEvent.Source source,
            Audience audience,
            LiveVoiceTurn live) {
        String name = sender.getName().getString();
        runtime.memory().book(owner).touch(sender.getUUID(), name, System.currentTimeMillis());
        if (sender.getUUID().equals(owner)) {
            runtime.socialDirector()
                    .ownerSpoke(owner, runtime.server().overworld().getGameTime());
            // The owner's own words may move the face; a guest line never does.
            runtime.companions().find(owner).ifPresent(companion -> companion.moodCue(text));
        } else {
            runtime.socialDirector().guestSpoke(owner);
        }
        var line = new BrainEvent.PlayerSaid(
                sender.getUUID(), name, text, source, audience, OwnerFocusBuilder.capture(sender), live);
        boolean deferWait = LocalOrders.isConversationalWait(text)
                && runtime.companions()
                        .find(owner)
                        .filter(companion -> companion.executionCoordinator().hasActiveWork())
                        .isPresent();
        if (deferWait || !LocalOrderExecutor.tryRun(runtime, sender, owner, line)) {
            runtime.sessions().post(owner, line);
        }
    }
}
