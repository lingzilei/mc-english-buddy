package dev.friendai.task;

import dev.friendai.agent.autonomy.FreeTimeService;
import dev.friendai.agent.goal.GoalService;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionLifeData;
import dev.friendai.entity.ExpeditionChunkHorizon;
import dev.friendai.execution.settings.ResourceSearchSettings;
import dev.friendai.execution.settings.TaskRuntimeSettings;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.acquisition.WorkAllowance;
import dev.friendai.features.creative.CreativeAction;
import dev.friendai.features.creative.CreativeActionContext;
import dev.friendai.features.knowledge.ResourceKnowledge;
import dev.friendai.features.knowledge.search.SearchHintStore;
import dev.friendai.features.memory.MemoryViewers;
import dev.friendai.features.mining.MiningRuntimeSettings;
import dev.friendai.features.placements.minecraft.PlacedService;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.features.survival.minecraft.FoodSubtaskFactory;
import dev.friendai.features.trading.TradeAuthority;
import dev.friendai.features.trading.TradeBook;
import dev.friendai.features.trading.minecraft.trading.*;
import dev.friendai.foundation.diagnostics.LogContext;
import dev.friendai.foundation.spatial.BlockList;
import dev.friendai.foundation.spatial.PathingConfig;
import dev.friendai.foundation.spatial.TickWorkBudget;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.persistence.knowledge.KnowledgeStore;
import dev.friendai.infrastructure.persistence.memory.MemoryStore;
import dev.friendai.infrastructure.persistence.trading.TradeStore;
import dev.friendai.perception.resource.ObservationScheduler;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.server.agent.CompanionSessions;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.server.creative.CreativeModeService;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.tools.MinecraftFoodSubtaskFactory;
import dev.friendai.server.instructions.SkillService;
import dev.friendai.server.memory.TrustConfirmations;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.task.structure.StructureBuilder;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

public record TaskContext(
        CompanionEntity companion,
        ServerLevel level,
        ExecutionCoordinator execution,
        CreativeActionContext creativeActionContext,
        ServerSettings serverSettings,
        LogContext logContext,
        StructureBuilder structureBuilder) {
    private static final FoodSubtaskFactory FOOD_SUBTASKS = new MinecraftFoodSubtaskFactory();

    /** The historical shape: a context without captured diagnostic provenance or a structure builder. */
    public TaskContext(
            CompanionEntity companion,
            ServerLevel level,
            ExecutionCoordinator execution,
            CreativeActionContext creativeActionContext,
            ServerSettings serverSettings,
            LogContext logContext) {
        this(companion, level, execution, creativeActionContext, serverSettings, logContext, StructureBuilder.NONE);
    }

    /** The historical shape: a context without captured diagnostic provenance. */
    public TaskContext(
            CompanionEntity companion,
            ServerLevel level,
            ExecutionCoordinator execution,
            CreativeActionContext creativeActionContext,
            ServerSettings serverSettings) {
        this(companion, level, execution, creativeActionContext, serverSettings, LogContext.NONE);
    }

    public TaskContext {
        logContext = logContext == null ? LogContext.NONE : logContext;
        structureBuilder = structureBuilder == null ? StructureBuilder.NONE : structureBuilder;
    }

    /** The same world context carrying another diagnostic identity; authority and settings are untouched. */
    public TaskContext withLogContext(LogContext context) {
        return new TaskContext(
                companion, level, execution, creativeActionContext, serverSettings, context, structureBuilder);
    }

    /** The same world context with the runtime's structure builder; authority and settings are untouched. */
    public TaskContext withStructureBuilder(StructureBuilder builder) {
        return new TaskContext(companion, level, execution, creativeActionContext, serverSettings, logContext, builder);
    }

    public TaskContext(
            CompanionEntity companion,
            ServerLevel level,
            ExecutionCoordinator execution,
            CreativeActionContext creativeActionContext) {
        this(companion, level, execution, creativeActionContext, companion.serverSettings());
    }

    public TaskContext(CompanionEntity companion, ServerLevel level, ExecutionCoordinator execution) {
        this(companion, level, execution, null, companion.serverSettings());
    }
    /** The context of a task it ticks itself, for tests and for tasks that run others. */
    public TaskContext(CompanionEntity companion, ServerLevel level) {
        this(companion, level, companion.executionCoordinator(), null, companion.serverSettings());
    }

    public TaskRuntimeSettings settings() {
        return serverSettings.tasks();
    }

    /**
     * The action the running plan starts after this task, when one is already decided. A task whose result the plan
     * consumes can use it to wait for its own outcome instead of letting the next action start empty; a direct task
     * outside a plan has none.
     */
    public java.util.Optional<dev.friendai.execution.queue.QueuedStep> followingPlannedAction() {
        return execution == null ? java.util.Optional.empty() : execution.followingPlannedAction();
    }

    /** The material the remaining queued work still needs; a pillar, bridge or platform must not spend it. */
    public dev.friendai.foundation.spatial.MaterialReserve materialReserve() {
        return companion.materialReserve();
    }

    public boolean tradingEnabled() {
        return serverSettings.trading().enabled();
    }

    public PathingConfig pathingConfig() {
        return serverSettings.pathing();
    }

    /** Whether a valuable drop is protected before its block is broken, and what that may cost. */
    public MiningRuntimeSettings mining() {
        return serverSettings.mining();
    }

    /** The blocks whose drop is worth protecting, as the kernel-facing list: the kernel names no feature type. */
    public BlockList valuableBlocks() {
        return serverSettings.mining().valuable();
    }

    public BlockList breakList() {
        return serverSettings.breakList();
    }

    /**
     * The nanos this tick may spend on one route search: one server-wide slice shared by every companion, so several
     * difficult routes on the same tick cost the server one search budget rather than one each. A lone companion
     * still receives its own {@code pathing.searchBudgetMs} when that is smaller than the whole tick's slice.
     */
    public long searchBudgetNanos() {
        long each = Math.max(0, pathingConfig().searchBudgetMs()) * 1_000_000L;
        if (each == 0L) return 0L; // a caller that switched searching off keeps it off
        long tick = Math.max(0, pathingConfig().searchBudgetPerTickMs()) * 1_000_000L;
        long share = runtime().searchBudget().open(level.getGameTime(), tick, System::nanoTime);
        return Math.min(each, share);
    }

    /**
     * The planner work one acquisition step may spend in this tick. A step is a decision, so it always receives at
     * least one full pass's bound — another companion spending the tick must never turn a plannable order into a
     * reported planning limit. Every candidate the decision asks about shares this one allowance, so a station check
     * and the allocation that follows it together cost one pass rather than one each, and what was really spent is
     * debited to the server-wide ledger.
     */
    public WorkAllowance planningAllowance() {
        TickWorkBudget ledger = runtime().planningBudget();
        int remaining = ledger.open(level.getGameTime(), TickWorkBudget.DEFAULT_UNITS);
        int share = Math.max(WorkAllowance.DEFAULT_EVALUATIONS, remaining);
        return WorkAllowance.sharing(share, share * 2, ledger::spent);
    }

    /**
     * The planner work optional questions — a material-reserve refresh — may spend. Unlike a decision this is
     * deferrable, so it only receives what this tick still has, and a spent ledger makes it report its plans as
     * work-limited so the caller waits for the next refresh instead of deciding from a truncated search.
     */
    public WorkAllowance reserveAllowance() {
        TickWorkBudget ledger = runtime().planningBudget();
        int remaining = ledger.open(level.getGameTime(), TickWorkBudget.DEFAULT_UNITS);
        int evaluations = Math.max(WorkAllowance.MINIMUM_EVALUATIONS, remaining);
        return WorkAllowance.sharing(evaluations, evaluations * 2, ledger::spent);
    }

    public BlockList placeList() {
        return serverSettings.placeList();
    }

    public int autoMineMinBlocks() {
        return serverSettings.autoMineMinBlocks();
    }

    public int foodLevel() {
        return companion.hunger().food();
    }

    public FoodSubtaskFactory foodSubtasks() {
        return FOOD_SUBTASKS;
    }

    public void addBlockExhaustion() {
        companion.hunger().addExhaustion(CompanionEntity.EXHAUSTION_BLOCK);
    }

    public List<String> keepItems() {
        return serverSettings.autonomy().keepItems();
    }

    public Optional<ServerPlayer> owner() {
        return companion.owner();
    }

    public boolean canUseCreativeAction(CreativeAction action) {
        return CreativeModeService.isActionAuthorized(companion, creativeActionContext, action);
    }

    /** Whether scaffolding may be placed without spending an item, as the creative materials rule allows. */
    public boolean creativeMaterials() {
        return canUseCreativeAction(CreativeAction.FREE_MATERIALS);
    }

    public boolean flightAuthorized() {
        return canUseCreativeAction(CreativeAction.FLIGHT);
    }

    public boolean passiveFlightAllowed() {
        return CreativeModeService.ownerMayUsePassiveFlight(companion);
    }

    public boolean defaultActivity() {
        return execution != null && execution.currentIsDefaultActivity();
    }

    public void debug(String text) {
        if (execution != null) execution.debug(text);
    }

    /** Posts a notable task observation through the active execution boundary. */
    public void notice(String text) {
        if (execution != null) execution.notice(text);
    }

    public void routineNotice(String text) {
        if (execution != null) execution.routineNotice(text);
    }

    /** Opens a nested span for composed work; a detached span when there is no runner or depth is exhausted. */
    public dev.friendai.execution.log.TaskLogSpan beginSpan(
            String operation, String reason, java.util.Map<String, String> facts) {
        return execution == null
                ? dev.friendai.execution.log.TaskLogSpan.none(operation)
                : execution.beginSpan(logContext, operation, reason, facts);
    }

    /** The child context of a span: same authority, settings and execution, plus the span identity. */
    public TaskContext forSpan(dev.friendai.execution.log.TaskLogSpan span) {
        return span == null ? this : withLogContext(span.context());
    }

    /**
     * Publishes one decision the task already made (selected step, strategy, recipe, station). Safe, already-computed
     * facts only: logging never performs a second world scan and never changes the task's choice.
     */
    public void decision(String event, String reason, java.util.Map<String, String> facts) {
        if (execution != null) execution.decision(event, reason, facts);
    }

    /**
     * Publishes one structured phase fact through the runner. A phase change is immediate, a repeated PROGRESS is
     * throttled, and nothing here posts a brain event or changes what the task does.
     */
    public void progress(dev.friendai.task.TaskPhase phase, int percent, String reason, String detail, long stamp) {
        if (execution != null) execution.progress(phase, percent, reason, detail, stamp);
    }
    /** The running task belongs to free time, which follows stricter rules than an owner order. */
    public boolean autonomous() {
        return execution != null && execution.autonomousActive();
    }
    /** Owner-scoped resource evidence for world tasks. The server state itself is never exposed to features. */
    public ResourceCandidates resources() {
        return runtime().resourceCandidates();
    }

    public KnowledgeStore knowledge() {
        return runtime().knowledge();
    }
    /** The companion owner's knowledge book without exposing the persistence store to a feature task. */
    public ResourceKnowledge ownerKnowledge() {
        UUID owner = companion.ownerUuid();
        if (owner == null) throw new IllegalStateException("owner knowledge is unavailable without an owner");
        return runtime().knowledge().book(owner);
    }

    public SearchHintStore searchHints() {
        return runtime().searchHints();
    }

    public ObservationScheduler observations() {
        return runtime().observations();
    }

    public FreeTimeService freeTime() {
        return runtime().freeTime();
    }

    public CompanionSessions sessions() {
        return runtime().sessions();
    }

    /**
     * Re-resolves a saved actor's current access. A checkpoint stores only a principal UUID; the access level is
     * always derived from the owner and trust data that exists now.
     */
    public Caller currentCaller(UUID principal) {
        return runtime().sessions().currentCaller(companion, principal);
    }
    /** Trading authority for an owner, without exposing the session service to feature adapters. */
    public TradeAuthority tradeAuthorityFor(UUID owner) {
        return runtime().sessions().tradeAuthorityFor(owner);
    }

    public void postWorldNotice(UUID owner, String message) {
        runtime().sessions().post(owner, new BrainEvent.WorldNotice(message));
    }

    /** Sets the owner's respawn point from a sleep task without exposing the companion-life store. */
    public void setRespawnPoint(UUID owner, CompanionLifeData.RespawnPoint point) {
        runtime().companionLife().setRespawnPoint(owner, point);
    }

    public ExpeditionChunkHorizon.Lease requestExpeditionChunk(ChunkPos chunk) {
        UUID owner = companion.ownerUuid();
        if (owner == null) throw new IllegalStateException("chunk lease is unavailable without an owner");
        return runtime().chunkLoader().expeditionHorizon().request(owner, level, chunk);
    }

    public ServerConfig config() {
        return runtime().config();
    }
    /** Feature-owned place operations; the service holds only the owner-book and settings providers. */
    public PlaceService placeService() {
        return runtime().placeService();
    }

    /** The place book through the world-layer port, so a kernel task never names the places feature. */
    public PlaceLookup placeLookup() {
        return runtime().placeService();
    }
    /** Search-specific policy values, detached from the server configuration representation. */
    public ResourceSearchSettings resourceSearchSettings() {
        var config = runtime().config();
        var resources = config.tasks.resources;
        return new ResourceSearchSettings(
                resources.allowExpeditions,
                config.companion.chunkLoading.enabled,
                resources.localRadius,
                resources.localTicks,
                resources.expeditionRadius,
                resources.expeditionTicks,
                resources.escort());
    }

    /** Feature-owned placed-ledger operations, backed by this server's owner books. */
    public PlacedService placedService() {
        return runtime().placedService();
    }

    public dev.friendai.features.inventory.minecraft.storage.StorageIndexService storage() {
        return runtime().storage();
    }

    public TradeStore trading() {
        return runtime().trading();
    }
    /** The owner's observed trades without exposing the persistence store to a feature adapter. */
    public TradeBook tradeBook(UUID owner) {
        return runtime().trading().book(owner);
    }

    public MerchantLeases merchantLeases() {
        return runtime().merchantLeases();
    }

    public TradeSessionGuard tradeSessionGuard() {
        return runtime().tradeSessionGuard();
    }

    public TraderObserver traderObserver() {
        return runtime().traderObserver();
    }

    public BarterDropTracker barterDropTracker() {
        return runtime().barterDropTracker();
    }

    public PiglinBarterAdapter piglinBarterAdapter() {
        return runtime().piglinBarterAdapter();
    }

    public MerchantAdapter merchantAdapter() {
        return runtime().merchantAdapter();
    }

    public CompanionLifeData companionLife() {
        return runtime().companionLife();
    }

    public MemoryStore memory() {
        return runtime().memory();
    }

    public MemoryViewers memoryViewers() {
        return runtime().memoryViewers();
    }

    public GoalService goals() {
        return runtime().goals();
    }

    public SkillService skills() {
        return runtime().skills();
    }

    public TrustConfirmations trust() {
        return runtime().trust();
    }

    /** The shared bounded writer for a checkpoint a task keeps off its own tick. */
    public java.util.concurrent.Executor checkpointWriter() {
        var writer = runtime().storeWriter();
        return command -> {
            if (!writer.trySubmit(command)) {
                throw new java.util.concurrent.RejectedExecutionException("owner writer is full");
            }
        };
    }

    private ServerRuntime runtime() {
        return ServerRuntimeRegistry.getOrCreate(level.getServer());
    }
}
