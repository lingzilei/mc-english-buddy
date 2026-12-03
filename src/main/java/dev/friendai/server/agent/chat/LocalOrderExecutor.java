package dev.friendai.server.agent.chat;

import dev.friendai.agent.chat.LocalOrders;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Runs an exact local order through the same tool registry the model uses. */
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
        String tool = parsed.get().name();
        ToolResult result = runtime.sessions().runTool(owner, parsed.get(), caller, line.source());
        sender.sendSystemMessage(message(tool, result, caller));
        String reply = acknowledgement(tool, caller.access(), result.error());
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

    private static String acknowledgement(String tool, AccessLevel access, boolean failed) {
        String line = switch (tool) {
            case "follow_player" -> access == AccessLevel.OWNER ? "Following you." : "Following my owner.";
            case "stay" -> "Staying here.";
            case "go_to" -> access == AccessLevel.OWNER ? "Coming to you." : "Coming to my owner.";
            case "stop" -> "Stopped.";
            default -> "";
        };
        return failed && !line.isEmpty() ? "I couldn't do that." : line;
    }

    private static Component message(String tool, ToolResult result, Caller caller) {
        if (result.error() && caller.access() == AccessLevel.GUEST) {
            return Component.translatable("friendai.error.access");
        }
        if (result.error()) {
            return Component.translatable("friendai.local_order.failed", result.content());
        }
        if (caller.access() != AccessLevel.OWNER && (tool.equals("follow_player") || tool.equals("go_to"))) {
            return Component.translatable("friendai.local_order.result", result.content());
        }
        return switch (tool) {
            case "follow_player" -> Component.translatable("friendai.local_order.follow");
            case "stay" -> Component.translatable("friendai.local_order.stay");
            case "go_to" -> Component.translatable("friendai.local_order.come");
            case "stop" -> Component.translatable("friendai.local_order.stop");
            default -> Component.translatable("friendai.local_order.result", result.content());
        };
    }

    private static AccessLevel access(ServerRuntime runtime, UUID owner, ServerPlayer sender) {
        if (sender.getUUID().equals(owner)) {
            return AccessLevel.OWNER;
        }
        return runtime.memory().book(owner).isTrusted(sender.getUUID()) ? AccessLevel.TRUSTED : AccessLevel.GUEST;
    }
}
