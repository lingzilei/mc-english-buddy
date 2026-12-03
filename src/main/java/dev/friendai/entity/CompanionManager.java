package dev.friendai.entity;

import dev.friendai.features.navigation.minecraft.task.FollowTask;
import dev.friendai.features.survival.DeathRecord;
import dev.friendai.features.survival.minecraft.task.SleepTask;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.world.movement.LevelCellView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Keeps track of loaded companions and guarantees one per owner. */
public final class CompanionManager {
    public interface Listener {
        void onRemoved(UUID owner);
    }

    private static final Map<MinecraftServer, CompanionManager> INSTANCES = new WeakHashMap<>();
    /** Live task evidence crosses a death within the current server session. */
    private record TransientCarry(
            List<dev.friendai.features.cooking.minecraft.FurnaceJob> furnaces,
            List<dev.friendai.features.crafting.StationLease.Kept> leases,
            ExecutionCoordinator.DeliveryDeathCarry delivery) {}

    private record PendingDeath(UUID entity, long tick) {}

    private final MinecraftServer server;
    private ServerRuntime runtime;
    private final Map<UUID, CompanionEntity> byOwner = new HashMap<>();
    private final Map<UUID, PendingDeath> pendingDeaths = new HashMap<>();
    private final Map<UUID, TransientCarry> transientCarry = new HashMap<>();
    private final List<Listener> listeners = new ArrayList<>();

    private CompanionManager(MinecraftServer server) {
        this.server = server;
    }

    public static synchronized CompanionManager get(MinecraftServer server) {
        return INSTANCES.computeIfAbsent(server, CompanionManager::new);
    }
    /** Detaches this server's owner-thread index after runtime shutdown. */
    public static synchronized void close(MinecraftServer server) {
        INSTANCES.remove(server);
    }

    public void attachRuntime(ServerRuntime runtime) {
        ServerRuntime attached = java.util.Objects.requireNonNull(runtime, "runtime");
        if (attached.server() != server) {
            throw new IllegalArgumentException("companion manager and runtime belong to different servers");
        }
        if (this.runtime != null && this.runtime != attached) {
            throw new IllegalStateException("companion manager already belongs to another runtime");
        }
        this.runtime = attached;
    }

    private ServerRuntime runtime() {
        if (runtime == null) throw new IllegalStateException("companion manager has no server runtime");
        return runtime;
    }

    public Optional<CompanionEntity> find(UUID owner) {
        return Optional.ofNullable(byOwner.get(owner)).filter(e -> !e.isRemoved());
    }
    /** Loaded companions that have not been removed. */
    public List<CompanionEntity> all() {
        return byOwner.values().stream().filter(e -> !e.isRemoved()).toList();
    }
    /** Indexes a loaded companion. A second companion of the same owner is discarded. */
    public void register(CompanionEntity entity) {
        UUID owner = entity.ownerUuid();
        if (owner == null) {
            return;
        }
        CompanionEntity existing = byOwner.get(owner);
        PendingDeath pending = pendingDeaths.get(owner);
        if (pending != null && !pending.entity().equals(entity.getUUID())) {
            pendingDeaths.remove(owner);
        }
        if (existing != null && existing != entity && !existing.isRemoved()) {
            entity.discard();
            return;
        }
        entity.syncCreativeModePreference();
        entity.syncOutlinePreference();
        byOwner.put(owner, entity);
        if (existing != entity) runtime().skinHandler().restore(entity);
        if (entity.hasCustomName()) {
            // Saves made before the name tag was shown carry a name but not the visible flag.
            entity.setCustomNameVisible(true);
        }
        if (server.getPlayerList().getPlayer(owner) == null)
            entity.executionCoordinator().suspend();
        else entity.executionCoordinator().resume();
    }

    public void unregister(CompanionEntity entity) {
        UUID owner = entity.ownerUuid();
        if (owner != null && byOwner.get(owner) == entity) {
            byOwner.remove(owner);
            runtime().skinHandler().onRemoved(entity);
            new ArrayList<>(listeners).forEach(l -> l.onRemoved(owner));
        }
    }

    public void addListener(Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }
    /** Called only from the entity's actual death path; removals and unloads do not qualify. */
    public void onDeath(
            CompanionEntity companion,
            ServerLevel level,
            DamageSource source,
            List<CompanionEntity.DeathDrop> dropped) {
        UUID owner = companion.ownerUuid();
        if (owner == null) {
            return;
        }
        CompanionCarryData.get(server)
                .record(owner, companion.captureCarry(), deathOf(companion, level, source, dropped));
        transientCarry.put(
                owner,
                new TransientCarry(
                        companion.furnaceJobs().all(),
                        companion.stationLease().snapshot(),
                        companion
                                .executionCoordinator()
                                .captureDeliveryDeathCarry(dropped.stream()
                                        .map(CompanionEntity.DeathDrop::deliveryItemId)
                                        .filter(java.util.Objects::nonNull)
                                        .collect(java.util.stream.Collectors.toUnmodifiableSet()))));
        pendingDeaths.put(
                owner, new PendingDeath(companion.getUUID(), server.overworld().getGameTime()));
        String notice = canAutoRespawn(owner, runtime().companionLife())
                ? "friendai.companion.died.auto_respawn"
                : "friendai.companion.died";
        companion
                .owner()
                .ifPresent(player -> player.sendSystemMessage(Component.translatable(notice, companion.getName())));
    }

    private DeathRecord deathOf(
            CompanionEntity companion,
            ServerLevel level,
            DamageSource source,
            List<CompanionEntity.DeathDrop> dropped) {
        BlockPos pos = companion.blockPosition();
        Entity attacker = source.getEntity();
        String killer = attacker == null ? "" : attacker.getName().getString();
        List<UUID> entities = new ArrayList<>(dropped.size());
        List<String> stacks = new ArrayList<>(dropped.size());
        for (CompanionEntity.DeathDrop drop : dropped) {
            if (drop.entity() != null) {
                entities.add(drop.entity());
            }
            stacks.add(drop.stack());
        }
        DeathRecord.Drops drops = new DeathRecord.Drops(entities, stacks, unrecoverableSpot(level, pos, source));
        return new DeathRecord(
                level.dimension().identifier().getPath(),
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                source.getMsgId(),
                killer,
                level.getGameTime(),
                drops,
                respawnPointOf(companion.ownerUuid()));
    }

    /**
     * Lava, fire and the void destroy the drops before anyone can walk back: the stacks are still remembered, but the
     * recovery is not promised a trip that cannot succeed.
     */
    private static boolean unrecoverableSpot(ServerLevel level, BlockPos pos, DamageSource source) {
        if (source.is(DamageTypes.FELL_OUT_OF_WORLD) || pos.getY() < level.getMinY()) {
            return true;
        }
        BlockState state = level.getBlockState(pos);
        return level.getFluidState(pos).is(FluidTags.LAVA) || state.is(Blocks.FIRE) || state.is(Blocks.LAVA);
    }

    /** The configured fallback checkpoint at the time of death. */
    private DeathRecord.Respawn respawnPointOf(@Nullable UUID owner) {
        if (owner == null) {
            return null;
        }
        return runtime()
                .companionLife()
                .respawnPoint(owner)
                .map(point -> new DeathRecord.Respawn(
                        point.dimension().identifier().getPath(),
                        point.bed().getX(),
                        point.bed().getY(),
                        point.bed().getZ()))
                .orElse(null);
    }
    /** Replaces eligible dead companions after their entity-unload callback has removed the old index entry. */
    public void tick() {
        if (pendingDeaths.isEmpty()) return;
        CompanionLifeData life = runtime().companionLife();
        var settings = runtime().config().companion;
        long now = server.overworld().getGameTime();
        int delay = settings.respawnDelaySec * SharedConstants.TICKS_PER_SECOND;
        int timeout = settings.respawnTimeoutSec * SharedConstants.TICKS_PER_SECOND;
        for (Map.Entry<UUID, PendingDeath> entry : new ArrayList<>(pendingDeaths.entrySet())) {
            UUID owner = entry.getKey();
            PendingDeath death = entry.getValue();
            CompanionEntity indexed = byOwner.get(owner);
            if (indexed != null && !indexed.isRemoved()) {
                if (!indexed.getUUID().equals(death.entity())) {
                    pendingDeaths.remove(owner);
                }
                continue;
            }
            if (!canAutoRespawn(owner, life)) {
                // The carry stays in CompanionCarryData: the owner's next summon restores it.
                pendingDeaths.remove(owner);
                continue;
            }
            long elapsed = now - death.tick();
            if (elapsed < delay || (elapsed != timeout && (elapsed - delay) % SharedConstants.TICKS_PER_SECOND != 0)) {
                continue;
            }
            if (tryRespawn(owner, life, settings, elapsed >= timeout)) {
                pendingDeaths.remove(owner);
            }
        }
    }

    /** Whether this owner's dead companion is waiting for its automatic respawn, so a summon is not the answer. */
    public boolean awaitingRespawn(UUID owner) {
        return pendingDeaths.containsKey(owner)
                && canAutoRespawn(owner, runtime().companionLife());
    }

    private boolean canAutoRespawn(UUID owner, CompanionLifeData life) {
        return !server.isHardcore() && life.autoRespawn(owner);
    }

    private boolean tryRespawn(
            UUID owner, CompanionLifeData life, ServerConfig.CompanionSection settings, boolean deadline) {
        ServerLevel level = server.overworld();
        BlockPos spawn = null;
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        if (player != null && player.isAlive()) {
            ServerLevel ownerLevel = player.level();
            spawn = ownerSpawnSpot(ownerLevel, player.blockPosition(), player.onGround(), settings, deadline);
            if (spawn != null) {
                level = ownerLevel;
            } else if (!deadline) {
                return false;
            }
        }
        if (spawn == null) {
            CompanionLifeData.RespawnPoint point = life.respawnPoint(owner).orElse(null);
            if (point != null) {
                ServerLevel checkpointLevel = server.getLevel(point.dimension());
                if (checkpointLevel != null) {
                    spawn = bedSpawnSpot(checkpointLevel, point.bed());
                    if (spawn != null) {
                        level = checkpointLevel;
                    }
                }
            }
        }
        if (spawn == null) {
            BlockPos sharedSpawn = level.getRespawnData().pos();
            spawn = safeSpawnSpot(level, List.of(sharedSpawn));
            if (spawn == null) {
                // The shared spawn is a column, not a free cell: in a desert or under a build it can sit inside
                // sand or stone, and a body put there suffocates at once and dies again.
                spawn = surfaceSpawnSpot(level, sharedSpawn);
            }
        }
        CompanionEntity companion = FriendaiEntities.COMPANION.create(level, EntitySpawnReason.COMMAND);
        if (companion == null) {
            return false;
        }
        companion.setOwner(owner);
        companion.applyName(runtime().companionName(owner));
        companion.snapTo(spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5, 0.0F, 0.0F);
        if (!level.addFreshEntity(companion)) {
            // The carry and the pending death stay for the next attempt.
            return false;
        }
        register(companion);
        runtime().sessions().onEntityReplaced(owner);
        restoreCarry(companion, owner);
        return true;
    }

    private static final int OWNER_RESPAWN_RADIUS = 4;

    /**
     * A landing beside a living owner. Before the deadline only a cell outside the threat radius of every hostile will
     * do. At the deadline the owner is usually still in the fight that killed the companion, and the bed or the world
     * spawn can be hundreds of blocks away (a live session: a respawn there, then seven "too far" replies in a row), so
     * the search widens to the configured ring with the relaxed threat radius and then takes the nearest standing cell.
     * Only loaded columns are read, so a search at the edge of the loaded world never loads or generates a chunk on the
     * server thread. Public so a GameTest can search beside an unloaded chunk without an owner standing there.
     */
    @Nullable
    public static BlockPos ownerSpawnSpot(
            ServerLevel level,
            BlockPos feet,
            boolean ownerOnGround,
            ServerConfig.CompanionSection settings,
            boolean deadline) {
        BlockPos spot = standingSpot(level, feet, 1, OWNER_RESPAWN_RADIUS, settings.respawnThreatRadius);
        if (spot != null || !deadline) return spot;
        spot = standingSpot(
                level,
                feet,
                settings.respawnFallbackMinRadius,
                settings.respawnFallbackMaxRadius,
                settings.respawnFallbackThreatRadius);
        if (spot == null) spot = standingSpot(level, feet, 1, settings.respawnFallbackMaxRadius, 0);
        if (spot != null) return spot;
        // On a one-block pillar the owner's own cell is the only ground; sharing it still beats a distant bed.
        return ownerOnGround && standingGround(level, feet) && withinWorld(level, feet) ? feet : null;
    }

    /**
     * The nearest loaded standing cell whose column is {@code minRadius} to {@code maxRadius} blocks from the feet, at
     * most one block up or down so the surface above a cave never counts as nearby ground. A {@code threatRadius} of 0
     * ignores hostiles.
     */
    @Nullable
    private static BlockPos standingSpot(
            ServerLevel level, BlockPos feet, int minRadius, int maxRadius, int threatRadius) {
        List<Mob> hostiles = threatRadius <= 0
                ? List.of()
                : level.getEntitiesOfClass(
                        Mob.class,
                        new AABB(feet).inflate(maxRadius + threatRadius),
                        mob -> mob instanceof Enemy && mob.isAlive());
        for (BlockPos pos : BlockPos.withinBoxByManhattanDistance(feet, maxRadius, 1, maxRadius)) {
            if (Math.max(Math.abs(pos.getX() - feet.getX()), Math.abs(pos.getZ() - feet.getZ())) < minRadius) {
                continue;
            }
            if (withinWorld(level, pos)
                    && freeStandingCell(level, pos)
                    && clearOfHostiles(pos, hostiles, threatRadius)) {
                return pos.immutable();
            }
        }
        return null;
    }

    /**
     * A loaded column inside the build height and the world border over a harmless floor. The load check comes first:
     * reading a block of a column that is not loaded makes the server load or generate its chunk and wait for it.
     */
    private static boolean withinWorld(ServerLevel level, BlockPos pos) {
        return level.hasChunkAt(pos)
                && !level.isOutsideBuildHeight(pos.below())
                && !level.isOutsideBuildHeight(pos.above())
                && level.getWorldBorder().isWithinBounds(new AABB(pos))
                && !LevelCellView.hazardous(level.getBlockState(pos.below()));
    }

    private static boolean clearOfHostiles(BlockPos pos, List<Mob> hostiles, int threatRadius) {
        if (hostiles.isEmpty()) return true;
        Vec3 spawn = Vec3.atBottomCenterOf(pos);
        int radiusSquared = threatRadius * threatRadius;
        for (Mob hostile : hostiles) {
            if (hostile.distanceToSqr(spawn) <= radiusSquared) return false;
        }
        return true;
    }

    /** Applies the pending body, furnaces and leases to a freshly created companion and clears the record. */
    private void restoreCarry(CompanionEntity companion, UUID owner) {
        TransientCarry carried = transientCarry.remove(owner);
        if (carried != null) {
            companion.executionCoordinator().restoreDeliveryDeathCarry(carried.delivery());
        }
        CompanionCarryData.get(server).carry(owner).ifPresent(companion::restoreCarry);
        if (carried != null) {
            companion.furnaceJobs().restore(carried.furnaces());
            companion.stationLease().restore(carried.leases());
        }
        CompanionCarryData.get(server).clearCarry(owner);
    }

    @Nullable
    private BlockPos bedSpawnSpot(ServerLevel level, BlockPos foot) {
        if (!SleepTask.bedsWork(level) || !level.hasChunkAt(foot)) {
            return null;
        }
        BlockState footState = level.getBlockState(foot);
        if (!footState.is(BlockTags.BEDS)
                || !footState.hasProperty(BlockStateProperties.BED_PART)
                || !footState.hasProperty(HorizontalDirectionalBlock.FACING)
                || footState.getValue(BlockStateProperties.BED_PART) != BedPart.FOOT) {
            return null;
        }
        BlockPos head = foot.relative(footState.getValue(HorizontalDirectionalBlock.FACING));
        if (!level.hasChunkAt(head)) {
            return null;
        }
        BlockState headState = level.getBlockState(head);
        if (!headState.is(BlockTags.BEDS)
                || !headState.hasProperty(BlockStateProperties.BED_PART)
                || !headState.hasProperty(HorizontalDirectionalBlock.FACING)
                || headState.getValue(BlockStateProperties.BED_PART) != BedPart.HEAD
                || headState.getValue(HorizontalDirectionalBlock.FACING)
                        != footState.getValue(HorizontalDirectionalBlock.FACING)
                || !headState.hasProperty(BedBlock.OCCUPIED)
                || headState.getValue(BedBlock.OCCUPIED)) {
            return null;
        }
        List<BlockPos> candidates = new ArrayList<>();
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            candidates.add(foot.relative(direction));
            candidates.add(head.relative(direction));
        }
        return safeSpawnSpot(level, candidates);
    }

    /** How far around the shared spawn a free surface cell is looked for, in blocks. */
    static final int SURFACE_SEARCH_RADIUS = 8;

    /**
     * The nearest loaded surface cell around {@code origin} where a body stands free, nearest ring first; the top of
     * the origin's own column when none is free, which is still above ground instead of inside it.
     */
    public static BlockPos surfaceSpawnSpot(ServerLevel level, BlockPos origin) {
        List<BlockPos> candidates = new ArrayList<>();
        for (int ring = 0; ring <= SURFACE_SEARCH_RADIUS; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    BlockPos column = origin.offset(dx, 0, dz);
                    if (!level.hasChunkAt(column)) continue;
                    candidates.add(level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, column));
                }
            }
        }
        BlockPos safe = safeSpawnSpot(level, candidates);
        if (safe != null) return safe;
        return level.hasChunkAt(origin)
                ? level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin)
                : origin;
    }

    private static BlockPos safeSpawnSpot(ServerLevel level, List<BlockPos> candidates) {
        for (BlockPos pos : candidates) {
            if (freeStandingCell(level, pos)) {
                return pos;
            }
        }
        return null;
    }

    private static boolean freeStandingCell(ServerLevel level, BlockPos pos) {
        return standingGround(level, pos)
                && level.getEntities(null, new AABB(pos).expandTowards(0, 1, 0)).isEmpty();
    }

    /** Two loaded air blocks over a sturdy top face, whoever already stands there. */
    private static boolean standingGround(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) {
            return false;
        }
        BlockPos below = pos.below();
        return level.getBlockState(pos).isAir()
                && level.getBlockState(pos.above()).isAir()
                && level.getBlockState(below).isFaceSturdy(level, below, Direction.UP);
    }

    /** Spawns a companion next to the owner, or calls an existing companion over on foot. */
    public CompanionEntity summon(ServerPlayer owner) {
        ServerLevel level = (ServerLevel) owner.level();
        Optional<CompanionEntity> existing = find(owner.getUUID());
        if (existing.isPresent()) {
            CompanionEntity companion = existing.get();
            ensureName(companion);
            if (companion.level() == level) {
                // Summoning is the owner's command, even though the companion is the one that walks over.
                companion
                        .executionCoordinator()
                        .start(new FollowTask(false), "follow", null, false, ExecutionCoordinator.ORIGIN_COMMAND);
            }
            return companion;
        }
        CompanionEntity companion = FriendaiEntities.COMPANION.create(level, EntitySpawnReason.COMMAND);
        companion.setOwner(owner.getUUID());
        companion.applyName(runtime().companionName(owner.getUUID()));
        BlockPos spot = spawnSpot(level, owner);
        companion.snapTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, owner.getYRot() + 180.0F, 0.0F);
        if (!level.addFreshEntity(companion)) {
            // Do not index or consume the pending carry: a later summon retries with the state intact.
            return companion;
        }
        register(companion);
        // Auto-respawn may be off, or the server restarted between the death and this summon.
        if (CompanionCarryData.get(level.getServer()).carry(owner.getUUID()).isPresent()) {
            runtime().sessions().onEntityReplaced(owner.getUUID());
            restoreCarry(companion, owner.getUUID());
        }
        return companion;
    }

    /** Explicitly moves a loaded companion to its owner, preserving the index across dimension changes. */
    public boolean teleportToOwner(ServerPlayer owner) {
        Optional<CompanionEntity> found = find(owner.getUUID());
        if (found.isEmpty()) {
            return false;
        }
        CompanionEntity companion = found.get();
        ServerLevel level = (ServerLevel) owner.level();
        BlockPos spot = spawnSpot(level, owner);
        Vec3 target = new Vec3(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
        companion.getNavigation().stop();
        if (companion.level() == level) {
            companion.teleportTo(target.x, target.y, target.z);
            return true;
        }
        // Detach without notifying removal listeners: the replacement may load before the old entity unloads.
        byOwner.remove(owner.getUUID());
        Entity moved = companion.teleport(
                new TeleportTransition(level, target, Vec3.ZERO, owner.getYRot(), 0.0F, TeleportTransition.DO_NOTHING));
        if (moved instanceof CompanionEntity next) {
            register(next);
            return true;
        }
        byOwner.put(owner.getUUID(), companion);
        return false;
    }

    /** Tries nearby standing cells before falling back to the owner's own cell. */
    private static BlockPos spawnSpot(ServerLevel level, ServerPlayer owner) {
        Vec3 ahead = owner.position().add(owner.getLookAngle().multiply(1.5, 0, 1.5));
        BlockPos feet = owner.blockPosition();
        List<BlockPos> candidates = new ArrayList<>();
        candidates.add(BlockPos.containing(ahead));
        for (Direction direction : Direction.Plane.HORIZONTAL) {
            candidates.add(feet.relative(direction));
        }
        candidates.add(feet);
        for (BlockPos pos : candidates) {
            BlockPos below = pos.below();
            if (level.getBlockState(pos).isAir()
                    && level.getBlockState(pos.above()).isAir()
                    && level.getBlockState(below).isFaceSturdy(level, below, Direction.UP)
                    && level.getEntities(owner, new AABB(pos).expandTowards(0, 1, 0))
                            .isEmpty()) {
                return pos;
            }
        }
        return feet;
    }

    /** A loaded companion keeps the name it was given; an old save without one gets the owner's current name. */
    private void ensureName(CompanionEntity companion) {
        if (companion.hasCustomName()) {
            companion.setCustomNameVisible(true);
            return;
        }
        companion.applyName(runtime().companionName(companion.ownerUuid()));
    }

    /** Removes the owner's companion, dropping what it carries. Returns false if there was none. */
    public boolean dismiss(ServerPlayer owner) {
        Optional<CompanionEntity> existing = find(owner.getUUID());
        if (existing.isEmpty()) {
            return false;
        }
        CompanionEntity companion = existing.get();
        companion.dropInventory();
        companion.discard();
        unregister(companion);
        CompanionCarryData.get(server).clearCarry(owner.getUUID());
        transientCarry.remove(owner.getUUID());
        return true;
    }
}
