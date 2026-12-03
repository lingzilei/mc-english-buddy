package dev.friendai.server.runtime;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.places.minecraft.OwnerLandmarkWatch;
import dev.friendai.server.net.SkillsViewStream;
import dev.friendai.server.trading.TraderRefreshService;
import net.minecraft.server.MinecraftServer;

/** Preserves the existing END_SERVER_TICK order and each service's own cadence. */
public final class ServerTickPipeline {

    private final MinecraftServer server;
    private final ServerServiceGraph services;
    private final TraderRefreshService traderRefresh;
    private final OwnerRecordFlush ownerRecordFlush;
    private final OwnerLandmarkWatch landmarks;

    ServerTickPipeline(MinecraftServer server, ServerServiceGraph services, TraderRefreshService traderRefresh) {
        this.server = server;
        this.services = services;
        this.traderRefresh = traderRefresh;
        this.ownerRecordFlush = new OwnerRecordFlush(
                services.profileStore(),
                services.goalStore(),
                services.freeTimeStore(),
                services.socialMemoryStore(),
                services.terrainStore(),
                services.routines(),
                services::storeStatuses);
        this.landmarks = new OwnerLandmarkWatch(
                services.placeService(),
                () -> services.config().places.landmarks(),
                (owner, text) -> services.sessions().post(owner, new BrainEvent.WorldNotice(text)));
    }

    public void tick(ServerRuntime runtime) {
        long gameTime = server.overworld().getGameTime();
        services.barterDropTracker().expire(gameTime);
        services.tradeSessionGuard().tick(gameTime);
        traderRefresh.tick();
        services.observations().tick(server, gameTime);
        services.sessions().tick();
        runtime.socialDirector().tick(runtime);
        landmarks.tick(server, gameTime);
        services.terrainSampler().tick(runtime);
        services.chunkLoader().tick();
        CompanionManager.get(server).tick();
        services.tick(System.currentTimeMillis());
        services.memory().flushIfDue();
        services.transcripts().maintain(System.currentTimeMillis());
        services.transcripts().flushIfDue();
        services.knowledge().flushIfDue();
        services.places().flushIfDue();
        services.placed().flushIfDue();
        services.trading().flushIfDue();
        ownerRecordFlush.tick();
        runtime.debugStream().tick(runtime);
        runtime.memoryViewStream().tick(runtime);
        SkillsViewStream.tick(runtime);
        runtime.placeViewStream().tick(runtime);
        runtime.movementDebugStream().tick(runtime);
    }
}
