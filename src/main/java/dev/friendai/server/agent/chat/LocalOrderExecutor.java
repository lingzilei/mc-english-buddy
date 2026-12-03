package dev.friendai.server.agent.chat;

import com.google.gson.JsonObject;
import dev.friendai.agent.chat.LocalOrders;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.movement.PaceMode;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Runs an exact local order without opening a model turn. */
public final class LocalOrderExecutor {
    private LocalOrderExecutor() {}

    public static boolean tryRun(ServerRuntime runtime, ServerPlayer sender, UUID owner, BrainEvent.PlayerSaid line) {
        Optional<ToolCall> parsed = LocalOrders.parse(line.text());
        if (parsed.isEmpty()) {
            return false;
        }
        var companion = runtime.companions().find(owner).orElse(null);
        if (companion == null) {
            return false;
        }
        Caller caller = new Caller(line.playerUuid(), line.playerName(), access(runtime, owner, sender));
        ToolCall order = parsed.get();
        ToolResult result;
        if (caller.access() == AccessLevel.OWNER && owner.equals(caller.uuid()) && "stop".equals(order.name())) {
            runtime.sessions().stopByOwner(companion, "stopped by owner order");
            result = ToolResult.ok("stopped");
        } else {
            ToolCall action = runtime.config().chat.ownerRemote
                            && owner.equals(sender.getUUID())
                            && companion.level() != sender.level()
                    ? crossingOrder(order)
                    : order;
            result = runtime.sessions().runTool(owner, action, caller, line.source());
        }
        String confirmationKey = confirmationKey(order, caller.access(), result.error());
        Component confirmation = confirmationKey == null
                ? null
                : CompanionTranslations.resolve(UserMessage.of(confirmationKey), runtime.config().companion.language);
        sender.sendSystemMessage(message(result, caller.access(), confirmation));
        String reply = confirmation == null ? "" : confirmation.getString();
        if (line.liveVoice() != null && reply.isEmpty()) reply = result.content();
        if (!reply.isEmpty()) {
            runtime.sessions().recordLocalExchange(owner, line, caller.access(), reply);
            if (line.liveVoice() != null) {
                if (result.error()) line.liveVoice().fail(reply);
                else line.liveVoice().answer(reply);
            } else if (line.source() == BrainEvent.Source.VOICE) {
                CompanionSpeaker.speakLocalOrder(
                        runtime,
                        sender,
                        companion.getName().getString(),
                        reply,
                        companion.getUUID(),
                        runtime.config().chat.nearbyRadius(),
                        owner.equals(sender.getUUID()));
            }
        } else if (line.liveVoice() != null) {
            line.liveVoice().fail("The game provided no result. Check the game chat before repeating that request.");
        }
        return true;
    }

    private static ToolCall crossingOrder(ToolCall order) {
        String arrival = switch (order.name()) {
            case "go_to" -> "come";
            case "follow_player" -> "follow";
            default -> null;
        };
        if (arrival == null) return order;
        JsonObject arguments = new JsonObject();
        arguments.addProperty("dimension", "owner");
        arguments.addProperty("arrival", arrival);
        return new ToolCall(order.id(), "travel_through_portal", arguments, arguments.toString(), null);
    }

    private static String confirmationKey(ToolCall order, AccessLevel access, boolean failed) {
        String key = switch (order.name()) {
            case "follow_player" ->
                access == AccessLevel.OWNER ? "friendai.local_order.follow" : "friendai.local_order.follow_owner";
            case "stay" -> "friendai.local_order.stay";
            case "go_to" ->
                access == AccessLevel.OWNER ? "friendai.local_order.come" : "friendai.local_order.come_owner";
            case "stop" -> "friendai.local_order.stop";
            case "set_pace" ->
                switch (PaceMode.parseStrict(order.arguments().get("mode").getAsString())) {
                    case RUN -> "friendai.local_order.pace_run";
                    case WALK -> "friendai.local_order.pace_walk";
                    case AUTO -> null;
                };
            default -> null;
        };
        return key != null && failed ? "friendai.local_order.confirmation_failed" : key;
    }

    private static Component message(ToolResult result, AccessLevel access, Component confirmation) {
        if (result.error() && access == AccessLevel.GUEST) {
            return Component.translatable("friendai.error.access");
        }
        if (confirmation != null) {
            return confirmation;
        }
        if (result.error()) {
            return Component.translatable("friendai.local_order.failed", result.content());
        }
        return Component.translatable("friendai.local_order.result", result.content());
    }

    private static AccessLevel access(ServerRuntime runtime, UUID owner, ServerPlayer sender) {
        if (sender.getUUID().equals(owner)) {
            return AccessLevel.OWNER;
        }
        return runtime.memory().book(owner).isTrusted(sender.getUUID()) ? AccessLevel.TRUSTED : AccessLevel.GUEST;
    }
}
