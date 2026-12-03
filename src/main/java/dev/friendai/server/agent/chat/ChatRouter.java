package dev.friendai.server.agent.chat;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.features.conversation.*;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Sends chat messages addressed to a companion to the companion that should hear them. */
public final class ChatRouter {
    private ChatRouter() {}

    public static void register() {
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            var server = sender.level().getServer();
            if (server != null) {
                ServerRuntimeRegistry.find(server)
                        .ifPresent(runtime -> onChat(runtime, sender, message.signedContent()));
            }
        });
    }

    public static void onChat(ServerRuntime runtime, ServerPlayer player, String text) {
        // A yes/no answer to a pending trust request is handled before any companion sees the line,
        // but only when the companion is close enough to have heard it.
        boolean ownNear = CompanionRouting.ownWithinHearing(runtime, player);
        if (ownNear && runtime.trust().answer(player, text)) {
            return;
        }
        ServerConfig cfg = runtime.config();
        // Pick the recipient first: the name that counts is the one that is going to hear the line, not the
        // sender's own companion's name. A renamed companion answers to its current name; with no body in the world
        // (dead and waiting to respawn, or never summoned) the name kept in the owner's profile still counts, so a
        // renamed companion called by name can say it is coming back.
        Optional<UUID> recipient = CompanionRouting.route(runtime, player);
        String name = recipient
                .flatMap(owner -> nameOf(runtime, owner))
                .or(() -> nameOf(runtime, player.getUUID()))
                .orElseGet(() -> runtime.companionName(player.getUUID()));
        Optional<String> addressed = addressed(text, name, cfg);
        // An explicit name can still address a nearby companion that a distant owner used to reach as a guest.
        if (addressed.isEmpty()
                && cfg.chat.ownerRemote
                && !ownNear
                && recipient.filter(player.getUUID()::equals).isPresent()) {
            Optional<UUID> nearby = CompanionRouting.routeNearby(runtime, player);
            Optional<String> guestLine =
                    nearby.flatMap(owner -> nameOf(runtime, owner)).flatMap(other -> addressed(text, other, cfg));
            if (guestLine.isPresent()) {
                CompanionRouting.deliver(
                        runtime, player, nearby.orElseThrow(), guestLine.get(), BrainEvent.Source.CHAT);
                return;
            }
        }
        if (addressed.isPresent()) {
            if (recipient.isPresent()) {
                CompanionRouting.deliver(runtime, player, recipient.get(), addressed.get(), BrainEvent.Source.CHAT);
            } else if (CompanionRouting.hasOwnCompanion(runtime, player)) {
                player.sendSystemMessage(Component.translatable("friendai.companion.too_far"));
            } else if (runtime.companions().awaitingRespawn(player.getUUID())) {
                sendRespawning(player);
            } else if (cfg.chat.prefix != null
                    && !cfg.chat.prefix.isEmpty()
                    && text.stripLeading().startsWith(cfg.chat.prefix)) {
                player.sendSystemMessage(Component.translatable("friendai.voice.need_companion"));
            }
            return;
        }
        // A nearby guest recipient with a different name did not match. An explicit call to the owner's own pending
        // companion still gets its status, even though the normal recipient selection only sees living companions.
        if (recipient.isPresent()
                && runtime.companions().awaitingRespawn(player.getUUID())
                && addressed(text, runtime.companionName(player.getUUID()), cfg).isPresent()) {
            sendRespawning(player);
            return;
        }
        // The optional listen-all setting only targets the speaker's own companion.
        if (cfg.chat.listenAll && CompanionRouting.ownCanHear(runtime, player)) {
            CompanionRouting.deliver(runtime, player, player.getUUID(), text, BrainEvent.Source.CHAT);
        }
    }

    private static void sendRespawning(ServerPlayer player) {
        player.sendSystemMessage(Component.translatable("friendai.companion.respawning"));
    }

    private static Optional<String> nameOf(ServerRuntime runtime, UUID owner) {
        return runtime.companions()
                .find(owner)
                .map(companion -> companion.getName().getString())
                .filter(current -> !current.isBlank());
    }

    private static Optional<String> addressed(String text, String name, ServerConfig cfg) {
        return new AddressDetector(name, cfg.chat.prefix, cfg.chat.respondToName, false).match(text);
    }
}
