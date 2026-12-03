package dev.friendai.server.configuration;

import dev.friendai.execution.settings.TaskRuntimeSettings;
import dev.friendai.features.mining.MiningRuntimeSettings;
import dev.friendai.features.trading.TradingRuntimeSettings;
import dev.friendai.foundation.spatial.BlockList;
import dev.friendai.foundation.spatial.PathingConfig;
import dev.friendai.infrastructure.config.ServerConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Resolves mutable config DTOs into one immutable runtime snapshot. */
public final class ServerSettingsResolver {

    private ServerSettingsResolver() {}

    public static ServerSettings resolve(ServerConfig config, Consumer<String> unknownBreakEntry) {
        ServerConfig.TasksSection taskConfig = config.tasks;
        TaskRuntimeSettings tasks = new TaskRuntimeSettings(
                taskConfig.taskTimeoutSec,
                taskConfig.placeIntervalTicks,
                taskConfig.queueMaxJobs,
                taskConfig.queueMaxPlans,
                taskConfig.queueBlockedNoticeSec,
                taskConfig.queueMaxStepsPerAdd,
                taskConfig.defaultFollow,
                taskConfig.mineSearchRadius,
                taskConfig.treeSearchRadius,
                taskConfig.fellCollectDrops,
                taskConfig.mineCollectDrops,
                taskConfig.treePerception,
                taskConfig.treePerceptionRadius,
                config.structures.maxNearbySpawned,
                taskConfig.freeTimeWatchdogSec,
                Math.max(taskConfig.queueDecisionReminderSec, config.agent.recoveryCooldownSec));

        PathingConfig pathing = config.pathing.toPathingConfig();
        BlockList breakList = BlockList.parse(config.pathing.breakBlacklist, unknownBreakEntry);
        List<String> placeEntries = new ArrayList<>(config.pathing.breakBlacklist);
        if (config.pathing.placeBlacklist != null) placeEntries.addAll(config.pathing.placeBlacklist);
        BlockList placeList = BlockList.parse(placeEntries, ignored -> {});

        ServerConfig.TradingSection tradeConfig = taskConfig.trading;
        TradingRuntimeSettings trading = new TradingRuntimeSettings(
                tradeConfig.enabled,
                tradeConfig.idleRefresh,
                tradeConfig.observationRadius,
                tradeConfig.quoteFreshTicks,
                tradeConfig.locationFreshTicks,
                tradeConfig.idleRefreshIntervalTicks,
                tradeConfig.waitTicks,
                tradeConfig.maxWaitTicks,
                tradeConfig.maxBarterIngots,
                tradeConfig.barterDefaultIngots);

        ServerConfig.MiningSection miningConfig = config.mining;
        MiningRuntimeSettings mining = new MiningRuntimeSettings(
                miningConfig.protectDrops,
                BlockList.parse(miningConfig.valuableBlocks, ignored -> {}),
                miningConfig.catchBlocks);

        return new ServerSettings(
                tasks,
                pathing,
                breakList,
                placeList,
                config.autonomy.toSettings(),
                trading,
                config.places.autoMineMinBlocks,
                mining);
    }
}
