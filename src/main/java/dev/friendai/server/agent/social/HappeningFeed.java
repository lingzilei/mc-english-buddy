package dev.friendai.server.agent.social;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.social.ConversationCadence;
import dev.friendai.features.social.ProactiveChatFrequency;
import dev.friendai.foundation.social.Happening;
import dev.friendai.foundation.social.Happening.Kind;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.UUID;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;

/**
 * Turns the facts the server already sees into journal entries the companion may mention: a death, a respawn, a
 * change of dimension. Only the owner's own facts land in the owner's journal; nothing here reads chat.
 *
 * <p>Registered once from the mod entrypoint. Every handler is cheap: a lookup, one bounded entry, one dirty flag on
 * the memory book, which is flushed by the tick pipeline like every other owner record.
 */
public final class HappeningFeed {
    /** A return shorter than this is not worth a line. */
    private static final long RETURN_AFTER_MILLIS = 30L * 60L * 1_000L;

    private HappeningFeed() {}

    public static void register() {
        ServerLivingEntityEvents.AFTER_DEATH.register(HappeningFeed::afterDeath);
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> respawn(newPlayer));
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, from, to) -> dimension(player, to));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                ServerRuntimeRegistry.find(server).ifPresent(runtime -> joined(runtime, handler.getPlayer())));
        // Return evidence belongs to the server the player left; another world's runtime never sees it.
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> ServerRuntimeRegistry.find(server)
                .ifPresent(
                        runtime -> runtime.awayBook().left(handler.getPlayer().getUUID(), System.currentTimeMillis())));
    }

    private static final int STRUCTURE_REACH = 24;
    private static final int STRUCTURE_HEIGHT = 16;
    private static final long STRUCTURE_LOOK_TICKS = 100;
    private static final long MOVEMENT_WINDOW_TICKS = 1_200;

    /** One owner's observed episodes. The loaded-chunk scan never requests chunk generation. */
    static final class Observation {
        private boolean lowHealth;
        private boolean hungry;
        private boolean dusk;
        private boolean idle;
        private String biome;
        private StructureVisit structure;
        private ServerLevel level;
        private long lastSample;
        private int dimensionEntered;
        private long nextStructureLook;
        private long movementStart;
        private Vec3 origin;
        private Vec3 previous;
        private double path;
        private double spread;

        void sample(
                ServerRuntime runtime,
                ServerPlayer player,
                int now,
                ProactiveChatFrequency frequency,
                Predicate<String> firstVisit) {
            if (level != player.level()) {
                level = (ServerLevel) player.level();
                dimensionEntered = now;
                dusk = false;
                structure = null;
                nextStructureLook = now;
            }
            if (origin == null || dimensionEntered == now || now - lastSample > 40) {
                resetMovement(player.position(), now);
                idle = false;
                dusk = false;
            }
            lastSample = now;
            boolean health = player.getHealth() / player.getMaxHealth() <= (lowHealth ? 0.50 : 0.35);
            boolean food = eligibleHunger(player) && player.getFoodData().getFoodLevel() <= (hungry ? 11 : 8);
            boolean sunset = ConversationCadence.enabled(frequency, Kind.DUSK) && dusk(level);
            if (health && !lowHealth)
                event(runtime, player, now, Kind.LOW_HEALTH, ownerLabel(player) + " has low health");
            if (food && !hungry) event(runtime, player, now, Kind.HUNGER, ownerLabel(player) + " has a low hunger bar");
            if (sunset && !dusk) event(runtime, player, now, Kind.DUSK, "daylight is about to end");
            lowHealth = health;
            hungry = food;
            dusk = sunset;

            if (ConversationCadence.enabled(frequency, Kind.BIOME)) {
                observeExploration(runtime, player, now, firstVisit);
            }
            if (ConversationCadence.enabled(frequency, Kind.IDLE)) {
                observeMovement(runtime, player, now);
            } else {
                resetMovement(player.position(), now);
                idle = false;
            }
        }

        private void observeExploration(
                ServerRuntime runtime, ServerPlayer player, int now, Predicate<String> firstVisit) {
            BlockPos pos = player.blockPosition();
            String biomeId = level.getBiome(pos)
                    .unwrapKey()
                    .map(key -> key.identifier().toString())
                    .orElse("");
            if (!biomeId.isEmpty() && !biomeId.equals(biome)) {
                boolean first = firstVisit.test("biome:" + biomeId);
                if (first && biome != null) {
                    record(
                            runtime,
                            player.getUUID(),
                            new Happening(
                                    Kind.BIOME,
                                    Happening.Importance.LOW,
                                    now,
                                    "biome:" + biomeId,
                                    ownerLabel(player) + " entered the " + displayId(biomeId) + " biome"));
                }
                biome = biomeId;
            }
            if (now >= nextStructureLook) {
                nextStructureLook = now + STRUCTURE_LOOK_TICKS;
                nearStructure(level, pos, firstVisit).ifPresent(visit -> {
                    structure = visit;
                    record(
                            runtime,
                            player.getUUID(),
                            new Happening(
                                    Kind.STRUCTURE,
                                    Happening.Importance.LOW,
                                    now,
                                    visit.key(),
                                    ownerLabel(player) + " is near a " + visit.name()));
                });
            }
        }

        private void observeMovement(ServerRuntime runtime, ServerPlayer player, int now) {
            Vec3 position = player.position();
            if (player.isPassenger() || player.isSleeping() || position.distanceToSqr(origin) > 24 * 24) {
                resetMovement(position, now);
                idle = false;
                return;
            }
            path += position.distanceTo(previous);
            spread = Math.max(spread, position.distanceTo(origin));
            previous = position;
            if (now - movementStart < MOVEMENT_WINDOW_TICKS) return;
            boolean still = spread <= 1.5;
            boolean loop = path >= 24 && position.distanceToSqr(origin) <= 4 * 4;
            if ((still || loop) && !idle) {
                event(
                        runtime,
                        player,
                        now,
                        Kind.IDLE,
                        still
                                ? ownerLabel(player) + " has stayed in one spot for about a minute"
                                : ownerLabel(player)
                                        + " has walked around and returned to the same spot over the past minute");
            }
            idle = still || loop;
            resetMovement(position, now);
        }

        private void resetMovement(Vec3 position, long now) {
            origin = previous = position;
            movementStart = now;
            path = spread = 0;
        }

        boolean relevant(Happening happening, ServerPlayer player) {
            if (happening.kind().situation() && happening.tick() - dimensionEntered < 0) return false;
            return switch (happening.kind()) {
                case BIOME -> happening.key().equals("biome:" + biome);
                case STRUCTURE ->
                    structure != null
                            && happening.key().equals(structure.key())
                            && closeTo(player.blockPosition(), structure.bounds());
                case DUSK -> dusk((ServerLevel) player.level());
                case LOW_HEALTH -> player.getHealth() / player.getMaxHealth() <= 0.50;
                case HUNGER -> eligibleHunger(player) && player.getFoodData().getFoodLevel() <= 11;
                case IDLE -> idle && player.position().distanceToSqr(origin) <= 4 * 4;
                default -> true;
            };
        }
    }

    private static boolean eligibleHunger(ServerPlayer player) {
        return !player.getAbilities().invulnerable;
    }

    private static boolean dusk(ServerLevel level) {
        if (!level.dimensionType().hasSkyLight()
                || level.dimensionType().defaultClock().isEmpty()) return false;
        long time = Math.floorMod(level.getDefaultClockTime(), 24_000L);
        return time >= 11_000 && time < 12_000;
    }

    private record StructureVisit(String key, String name, BoundingBox bounds) {}

    private static java.util.Optional<StructureVisit> nearStructure(
            ServerLevel level, BlockPos pos, Predicate<String> first) {
        var chunks = level.getChunkSource();
        var registry = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        for (int x = SectionPos.blockToSectionCoord(pos.getX() - STRUCTURE_REACH);
                x <= SectionPos.blockToSectionCoord(pos.getX() + STRUCTURE_REACH);
                x++) {
            for (int z = SectionPos.blockToSectionCoord(pos.getZ() - STRUCTURE_REACH);
                    z <= SectionPos.blockToSectionCoord(pos.getZ() + STRUCTURE_REACH);
                    z++) {
                var chunk = chunks.getChunkNow(x, z);
                if (chunk == null) continue;
                for (var entry : chunk.getAllReferences().entrySet()) {
                    var references = entry.getValue().iterator();
                    while (references.hasNext()) {
                        long location = references.nextLong();
                        var startChunk = chunks.getChunkNow(ChunkPos.getX(location), ChunkPos.getZ(location));
                        if (startChunk == null) continue;
                        var start = startChunk.getStartForStructure(entry.getKey());
                        if (start == null || !start.isValid() || !closeTo(pos, start.getBoundingBox())) continue;
                        var id = registry.getKey(entry.getKey());
                        if (id == null) continue;
                        String key = "structure:" + level.dimension().identifier() + ":" + id + ":" + location;
                        if (first.test(key)) {
                            return java.util.Optional.of(
                                    new StructureVisit(key, displayId(id.toString()), start.getBoundingBox()));
                        }
                    }
                }
            }
        }
        return java.util.Optional.empty();
    }

    private static boolean closeTo(BlockPos pos, BoundingBox bounds) {
        int dx = Math.max(0, Math.max(bounds.minX() - pos.getX(), pos.getX() - bounds.maxX()));
        int dz = Math.max(0, Math.max(bounds.minZ() - pos.getZ(), pos.getZ() - bounds.maxZ()));
        return dx * dx + dz * dz <= STRUCTURE_REACH * STRUCTURE_REACH
                && pos.getY() >= bounds.minY() - STRUCTURE_HEIGHT
                && pos.getY() <= bounds.maxY() + STRUCTURE_HEIGHT;
    }

    private static String displayId(String id) {
        return id.replace("minecraft:", "").replace('_', ' ');
    }

    private static String ownerLabel(ServerPlayer player) {
        return "Your owner " + player.getName().getString();
    }

    private static void event(ServerRuntime runtime, ServerPlayer player, int tick, Kind kind, String text) {
        Happening.Importance importance =
                ConversationCadence.danger(kind) ? Happening.Importance.HIGH : Happening.Importance.LOW;
        record(runtime, player.getUUID(), new Happening(kind, importance, tick, kind.name() + ":" + tick, text));
    }

    private static void afterDeath(LivingEntity victim, DamageSource source) {
        if (!(victim.level() instanceof ServerLevel level)) {
            return;
        }
        ServerRuntimeRegistry.find(level.getServer()).ifPresent(runtime -> {
            String killer = source.getEntity() == null
                    ? ""
                    : source.getEntity().getName().getString();
            if (victim instanceof ServerPlayer player) {
                record(
                        runtime,
                        player.getUUID(),
                        new Happening(
                                Happening.Kind.DEATH,
                                Happening.Importance.HIGH,
                                (int) level.getGameTime(),
                                "death:" + level.getGameTime(),
                                ownerLabel(player) + " died" + (killer.isBlank() ? "" : " to " + killer)));
            } else if (victim instanceof CompanionEntity companion) {
                UUID owner = companion.ownerUuid();
                if (owner != null) {
                    record(
                            runtime,
                            owner,
                            new Happening(
                                    Happening.Kind.DEATH,
                                    Happening.Importance.NORMAL,
                                    (int) level.getGameTime(),
                                    "mydeath:" + level.getGameTime(),
                                    "You (the companion) died" + (killer.isBlank() ? "" : " to " + killer)));
                }
            }
        });
    }

    /** Called from the advancement mixin for an award that actually happened. */
    public static void advancement(ServerPlayer player, net.minecraft.advancements.AdvancementHolder holder) {
        var display = holder.value().display();
        if (display.isEmpty() || !display.get().announceToChat()) {
            return;
        }
        if (!(player.level() instanceof ServerLevel level)) {
            return;
        }
        ServerRuntimeRegistry.find(level.getServer())
                .ifPresent(runtime -> record(
                        runtime,
                        player.getUUID(),
                        new Happening(
                                Happening.Kind.ADVANCEMENT,
                                Happening.Importance.HIGH,
                                (int) level.getGameTime(),
                                "advancement:" + holder.id(),
                                ownerLabel(player) + " earned "
                                        + display.get().title().getString() + " — "
                                        + display.get().description().getString())));
    }

    private static void respawn(ServerPlayer player) {
        if (!(player.level() instanceof ServerLevel level)) {
            return;
        }
        ServerRuntimeRegistry.find(level.getServer()).ifPresent(runtime -> {
            var pos = player.blockPosition();
            record(
                    runtime,
                    player.getUUID(),
                    new Happening(
                            Happening.Kind.RESPAWN,
                            Happening.Importance.HIGH,
                            (int) level.getGameTime(),
                            "respawn:" + level.getGameTime(),
                            ownerLabel(player) + " respawned at " + pos.getX() + " " + pos.getY() + " " + pos.getZ()));
        });
    }

    private static void dimension(ServerPlayer player, net.minecraft.server.level.ServerLevel to) {
        ServerRuntimeRegistry.find(to.getServer())
                .ifPresent(runtime -> record(
                        runtime,
                        player.getUUID(),
                        new Happening(
                                Happening.Kind.DIMENSION,
                                Happening.Importance.NORMAL,
                                (int) to.getGameTime(),
                                "dimension:" + to.getGameTime(),
                                ownerLabel(player) + " went to "
                                        + to.dimension().identifier().getPath())));
    }

    private static void joined(ServerRuntime runtime, ServerPlayer player) {
        long away = runtime.awayBook().returned(player.getUUID(), System.currentTimeMillis());
        if (away < RETURN_AFTER_MILLIS) {
            // A quick reconnect, an unknown leave or an expired one is not news; only a real absence is worth a line.
            return;
        }
        long minutes = away / 60_000L;
        record(
                runtime,
                player.getUUID(),
                new Happening(
                        Happening.Kind.JOIN,
                        Happening.Importance.HIGH,
                        (int) runtime.server().overworld().getGameTime(),
                        "join:" + runtime.server().overworld().getGameTime(),
                        ownerLabel(player) + " came back after " + minutes + " minutes"));
    }

    /**
     * Records one happening with the configured secrets masked. The journal is read back into the prompt, so this is
     * the single place where a player-controlled name or a message reaches it: redact here, not at every call site.
     * It is also the one place that counts the happening in the owner's activity window, so the periodic summary can
     * tell silence from nothing-to-say.
     */
    private static void record(ServerRuntime runtime, UUID owner, Happening happening) {
        book(runtime, owner).ifPresent(book -> {
            // Counted before the write: a repeated key replaces an entry, but the server still saw this happening.
            runtime.socialDirector().activityOf(owner).event();
            String text = runtime.sessions().redactor().apply(happening.text());
            book.recordHappening(
                    owner,
                    text.equals(happening.text())
                            ? happening
                            : new Happening(
                                    happening.kind(), happening.importance(), happening.tick(), happening.key(), text));
        });
    }

    /** The owner's book, only when that owner has a companion: a player without one has nobody to tell. */
    private static java.util.Optional<dev.friendai.features.memory.MemoryBook> book(ServerRuntime runtime, UUID owner) {
        return runtime.companions()
                .find(owner)
                .map(companion -> runtime.memory().book(owner));
    }
}
