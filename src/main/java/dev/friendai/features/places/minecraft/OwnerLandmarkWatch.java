package dev.friendai.features.places.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.places.OwnerLandmarks;
import dev.friendai.foundation.places.PlaceValues;
import dev.friendai.foundation.spatial.Pos;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Remembers the owner's home and the villages they walk into without asking them, in the same book the
 * {@code remember_place} tool writes, and hands each new or moved place to {@code notice} so the companion can
 * tell the owner in its own words. Home follows the game's own respawn point: a change to a bed moves "home" there;
 * the first look after a start only fills in a missing "home", so a home the owner placed elsewhere is not overridden
 * by a bed they set long ago. Runs on the server thread once a second for each online owner with a companion.
 */
public final class OwnerLandmarkWatch {

    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/places");
    private static final int TICKS_BETWEEN_LOOKS = 20;

    private final PlaceService places;
    private final Supplier<OwnerLandmarks.Settings> settings;
    private final BiConsumer<UUID, String> notice;
    private final Map<UUID, Seen> seen = new HashMap<>();

    /** What this watch last saw of one owner; kept in memory only, a restart looks again. */
    private static final class Seen {
        boolean respawnSeen;
        ServerPlayer.RespawnConfig respawn;
        BoundingBox village;
    }

    public OwnerLandmarkWatch(
            PlaceService places, Supplier<OwnerLandmarks.Settings> settings, BiConsumer<UUID, String> notice) {
        this.places = Objects.requireNonNull(places, "places");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.notice = Objects.requireNonNull(notice, "notice");
    }

    public void tick(MinecraftServer server, long gameTime) {
        if (gameTime % TICKS_BETWEEN_LOOKS != 0) {
            return;
        }
        for (CompanionEntity companion : CompanionManager.get(server).all()) {
            UUID owner = companion.ownerUuid();
            ServerPlayer player = owner == null ? null : server.getPlayerList().getPlayer(owner);
            if (player != null) {
                observe(player, companion);
            }
        }
    }

    /** One look at {@code owner}: their respawn point and the village they stand in. */
    public void observe(ServerPlayer owner, CompanionEntity companion) {
        OwnerLandmarks.Settings allowed = settings.get();
        Seen state = seen.computeIfAbsent(owner.getUUID(), id -> new Seen());
        if (allowed.home()) {
            watchHome(owner, companion, state);
        }
        if (allowed.villages()) {
            watchVillage(owner, companion, state);
        }
    }

    /**
     * Remembers the village around {@code centre} unless the owner's book already has one closer than
     * {@code places.villageRadius}; announces only a new place. Public so a GameTest can drive it without a generated
     * village.
     */
    public void rememberVillage(
            ServerPlayer owner, CompanionEntity companion, String dimension, Pos centre, int radius) {
        int sameVillage = settings.get().sameVillageRadius();
        try {
            Optional<PlaceValues> village = OwnerLandmarks.village(
                    places.book(companion), dimension, centre, radius, sameVillage, owner.getUUID());
            if (village.isEmpty()) {
                return;
            }
            String name = places.rememberAsOwner(companion, village.get(), gameTime(companion))
                    .name();
            notice.accept(owner.getUUID(), OwnerLandmarks.villageNotice(ownerName(owner), name));
        } catch (IllegalArgumentException refused) {
            // A full book must not stop the game; the owner can still forget a place and the next visit retries.
            LOGGER.warn("Village not remembered: {}", refused.getMessage());
        }
    }

    private void watchHome(ServerPlayer owner, CompanionEntity companion, Seen state) {
        ServerPlayer.RespawnConfig respawn = owner.getRespawnConfig();
        if (state.respawnSeen && Objects.equals(respawn, state.respawn)) {
            return;
        }
        boolean firstLook = !state.respawnSeen;
        if (respawn == null) {
            remember(state, null);
            return;
        }
        ServerLevel level =
                owner.level().getServer().getLevel(respawn.respawnData().dimension());
        BlockPos bed = respawn.respawnData().pos();
        if (level == null) {
            remember(state, respawn);
            return;
        }
        if (!level.isLoaded(bed)) {
            return; // look again once the chunk is loaded rather than loading it from here
        }
        remember(state, respawn);
        if (!level.getBlockState(bed).is(BlockTags.BEDS)) {
            return;
        }
        String dimension = level.dimension().identifier().toString();
        boolean known =
                places.book(companion).find(OwnerLandmarks.HOME, dimension).isPresent();
        if (firstLook && known) {
            return;
        }
        try {
            Optional<PlaceValues> home =
                    OwnerLandmarks.home(places.book(companion), dimension, pos(bed), owner.getUUID());
            if (home.isEmpty()) {
                return;
            }
            String name = places.rememberAsOwner(companion, home.get(), gameTime(companion))
                    .name();
            notice.accept(owner.getUUID(), OwnerLandmarks.homeNotice(ownerName(owner), name, known));
        } catch (IllegalArgumentException refused) {
            LOGGER.warn("Home not remembered: {}", refused.getMessage());
        }
    }

    private void watchVillage(ServerPlayer owner, CompanionEntity companion, Seen state) {
        ServerLevel level = owner.level();
        StructureStart start =
                level.structureManager().getStructureWithPieceAt(owner.blockPosition(), StructureTags.VILLAGE);
        if (!start.isValid()) {
            return;
        }
        BoundingBox box = start.getBoundingBox();
        if (box.equals(state.village)) {
            return;
        }
        state.village = box;
        BlockPos middle = box.getCenter();
        // The box centre sits mid-height; the owner is walking the village's ground, so their height is the anchor's.
        Pos centre = new Pos(middle.getX(), owner.getBlockY(), middle.getZ());
        int radius = Math.max(box.getXSpan(), box.getZSpan()) / 2;
        rememberVillage(owner, companion, level.dimension().identifier().toString(), centre, radius);
    }

    private static void remember(Seen state, ServerPlayer.RespawnConfig respawn) {
        state.respawnSeen = true;
        state.respawn = respawn;
    }

    private static Pos pos(BlockPos block) {
        return new Pos(block.getX(), block.getY(), block.getZ());
    }

    private static long gameTime(CompanionEntity companion) {
        return companion.level().getGameTime();
    }

    private static String ownerName(ServerPlayer owner) {
        return owner.getName().getString();
    }
}
