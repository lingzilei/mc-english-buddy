package dev.friendai.client.voice;

import static dev.friendai.client.voice.LiveGameContext.CHAT_LINE_LIMIT;
import static dev.friendai.client.voice.LiveGameContext.CLOSE_HOSTILE_RADIUS;

import dev.friendai.entity.CompanionEntity;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;

/** Reads local world facts and the most recent visible game chat from each participant. */
final class LiveGameObservations {
    private static final int NEARBY_RADIUS = 16;
    private static final int MAX_CREATURE_TYPES = 3;
    private static final long RECENT_CHAT_MS = 45_000;
    private static final Pattern CHAT_SPACING = Pattern.compile("[\\p{Cntrl}\\p{Zl}\\p{Zp}\\s]+");

    private record ChatLine(ClientLevel level, String text, long time) {}

    private ChatLine playerChat;
    private ChatLine companionChat;

    LiveGameContext.Snapshot capture(LocalPlayer player, ClientLevel level, long now) {
        var nearby = level.getEntitiesOfClass(
                LivingEntity.class,
                player.getBoundingBox().inflate(NEARBY_RADIUS),
                entity -> (entity instanceof Enemy || entity instanceof Animal)
                        && entity.isAlive()
                        && entity.distanceToSqr(player) <= NEARBY_RADIUS * NEARBY_RADIUS);
        nearby.sort(Comparator.comparingDouble(player::distanceToSqr));
        var closeHostiles = nearby.stream()
                .filter(entity -> entity instanceof Enemy
                        && entity.distanceToSqr(player) <= CLOSE_HOSTILE_RADIUS * CLOSE_HOSTILE_RADIUS)
                .map(LiveGameObservations::creatureName)
                .distinct()
                .sorted()
                .limit(MAX_CREATURE_TYPES)
                .toList();
        String biome = level.getBiome(player.blockPosition())
                .unwrapKey()
                .map(key -> readable(key.identifier().getPath()))
                .orElse("unknown biome");
        String light =
                !level.dimensionType().hasSkyLight() ? "no daylight cycle" : level.isDarkOutside() ? "night" : "day";
        return new LiveGameContext.Snapshot(
                player.getName().getString(),
                light,
                biome,
                readable(level.dimension().identifier().getPath()),
                player.getHealth(),
                player.getMaxHealth(),
                player.getFoodData().getFoodLevel(),
                player.getMainHandItem().isEmpty() ? "empty hand" : itemName(player.getMainHandItem()),
                itemName(player.getOffhandItem()),
                creatureTypes(nearby, Enemy.class),
                creatureTypes(nearby, Animal.class),
                closeHostiles,
                action(ownedCompanion(level, player)),
                fresh(playerChat, level, now),
                fresh(companionChat, level, now));
    }

    void onPlayerChat(ClientLevel level, String message) {
        playerChat = chatLine(level, message);
    }

    void onGameMessage(ClientLevel level, LocalPlayer player, Component message, boolean overlay) {
        List<Component> parts = message.getSiblings();
        if (overlay || parts.size() != 2 || !message.getString(1).equals("<")) return;
        String line = parts.get(1).getString(162);
        if (!line.startsWith("> ")) return;
        var companion = ownedCompanion(level, player);
        if (companion != null
                && parts.getFirst().getString().equals(companion.getName().getString())) {
            companionChat = chatLine(level, line.substring(2));
        }
    }

    void clearChat() {
        playerChat = null;
        companionChat = null;
    }

    private static ChatLine chatLine(ClientLevel level, String text) {
        String clean = CHAT_SPACING.matcher(text).replaceAll(" ").strip();
        return new ChatLine(
                level,
                LiveGameContext.shorten(clean, CHAT_LINE_LIMIT),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    }

    private static String fresh(ChatLine line, ClientLevel level, long now) {
        return line != null && line.level() == level && now - line.time() < RECENT_CHAT_MS ? line.text() : "";
    }

    private static CompanionEntity ownedCompanion(ClientLevel level, LocalPlayer player) {
        String owner = player.getUUID().toString();
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof CompanionEntity companion
                    && companion.isAlive()
                    && owner.equals(companion.syncedOwner())) return companion;
        }
        return null;
    }

    private static String action(CompanionEntity companion) {
        if (companion == null) return "";
        if (companion.isUsingItem()) return "using " + itemName(companion.getUseItem());
        if (!companion.syncedPlaceItem().isEmpty())
            return "holding " + itemName(companion.syncedPlaceItem()) + " to place";
        if (companion.isThinking()) return "thinking";
        return "present";
    }

    private static List<String> creatureTypes(List<LivingEntity> nearby, Class<?> kind) {
        return nearby.stream()
                .filter(kind::isInstance)
                .map(LiveGameObservations::creatureName)
                .distinct()
                .limit(MAX_CREATURE_TYPES)
                .toList();
    }

    private static String creatureName(Entity entity) {
        return readable(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath());
    }

    private static String itemName(ItemStack item) {
        return item.isEmpty()
                ? ""
                : readable(BuiltInRegistries.ITEM.getKey(item.getItem()).getPath());
    }

    private static String readable(String registryPath) {
        return registryPath.replace('_', ' ');
    }
}
