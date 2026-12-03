package dev.friendai.server.agent;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.FriendaiMod;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalBoard;
import dev.friendai.agent.goal.GoalService;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.goal.OrderIntent;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.prompt.ContinuityPrompt;
import dev.friendai.agent.route.PlannerMode;
import dev.friendai.agent.turn.AccessResolver;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.BrainObservers;
import dev.friendai.agent.turn.BrainSettings;
import dev.friendai.agent.turn.CompanionBrain;
import dev.friendai.agent.turn.DebugLogObserver;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.agent.turn.MemorySource;
import dev.friendai.agent.turn.Persona;
import dev.friendai.agent.turn.PlannerAttempt;
import dev.friendai.agent.turn.Speaker;
import dev.friendai.debug.DebugService;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.history.TaskRecord;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.PlanRecord;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.construction.minecraft.build.ConstructionStructureBuilder;
import dev.friendai.features.instructions.minecraft.tool.SkillToolAccess;
import dev.friendai.features.memory.CompanionProfileRepository;
import dev.friendai.features.memory.MemoryActions;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.features.memory.MemoryLimits;
import dev.friendai.features.memory.MemoryPromptRenderer;
import dev.friendai.features.memory.PlayerRecord;
import dev.friendai.features.memory.PlayerRef;
import dev.friendai.features.memory.Subject;
import dev.friendai.features.memory.minecraft.tool.MemoryAccess;
import dev.friendai.features.memory.minecraft.tool.SelfAccess;
import dev.friendai.features.memory.minecraft.tool.TrustAccess;
import dev.friendai.features.memory.retrieval.MemoryRetrieval;
import dev.friendai.features.memory.retrieval.RetrievalCache;
import dev.friendai.features.memory.transcript.TranscriptBook;
import dev.friendai.features.memory.transcript.TranscriptEntry;
import dev.friendai.features.memory.transcript.TranscriptLimits;
import dev.friendai.features.memory.transcript.TranscriptObserver;
import dev.friendai.features.memory.transcript.TranscriptPolicy;
import dev.friendai.features.placements.minecraft.PlacedService;
import dev.friendai.features.places.PlaceCandidate;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.features.social.InteractionStyle;
import dev.friendai.features.trading.TradeAuthority;
import dev.friendai.features.trading.TradePromptSummary;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.diagnostics.DebugLog;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.teaching.TeachingContext.OutcomeKind;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.persistence.memory.MemoryStore;
import dev.friendai.infrastructure.persistence.places.PlaceStore;
import dev.friendai.infrastructure.persistence.trading.TradeStore;
import dev.friendai.infrastructure.persistence.transcript.TranscriptStore;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.server.agent.chat.CompanionSpeaker;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.agent.planner.PlannerInputFactory;
import dev.friendai.server.agent.tools.FriendaiTools;
import dev.friendai.server.agent.tools.GoalToolAccess;
import dev.friendai.server.agent.tools.ToolDependencies;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.server.execution.ExecutionCoordinator.RepairPlan;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.server.execution.persistence.TaskRestoreRegistry;
import dev.friendai.server.execution.tools.QueueToolAccess;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.server.execution.tools.TaskToolRuntime;
import dev.friendai.server.instructions.SkillService;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Owns one {@link CompanionBrain} per player and the LLM client they share. All methods run on the server thread. */
public final class CompanionSessions implements AutoCloseable, QueueToolAccess, GoalToolAccess, SkillToolAccess {
    private final MinecraftServer server;
    private final ServerBrainScheduler scheduler;
    private final MemoryStore memory;
    private final TranscriptStore transcripts;
    private final CompanionProfileRepository profiles;
    private final Supplier<ServerSettings> settings;
    private final SkillService skills;
    private final GoalService goals;
    private final TradeStore trading;
    private final PlaceStore places;
    private final PlaceService placeService;
    private final dev.friendai.agent.autonomy.FreeTimeService freeTimeService;
    private final PlacedService placedService;
    private final Supplier<PerceptionContext> perceptionContext;
    private final dev.friendai.features.knowledge.search.SearchHintStore searchHints;
    private final SessionRegistry sessions = new SessionRegistry();
    private final GoalOutcomeRecorder goalOutcomes;
    private final OwnerSkillTools ownerSkills;
    private final PlannerFacade plannersFacade;

    private boolean acceptingWork = true;

    /**
     * The owner's durable log directory inside the current world. One derivation, shared by {@code logs_search} and
     * the tests: a companion can only ever read the tree of the world it lives in.
     */
    public java.nio.file.Path logRootFor(UUID owner) {
        return dev.friendai.debug.LogPaths.ownerRoot(
                server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT), owner);
    }

    private final ToolRegistry<CompanionEntity> tools;
    private final dev.friendai.agent.tools.ToolCatalog toolCatalog;
    private final java.util.Set<String> restorableTaskNames;
    /** The plan-step tools by name, kept so a saved plan can be rebuilt after a reload. */
    private final Map<String, TaskToolDefinition> planTools;

    private final Map<String, TaskToolDefinition> taskTools;
    private final AgentGatewayFactory gateways = new AgentGatewayFactory();
    private final DebugService debug;
    private final PlannerAdapter planners;
    private final FreeTimeDriver freeTime;
    private final RoutineDriver routines;
    private final AgentIdleTick idleTick;
    private ServerConfig config;

    public CompanionSessions(
            MinecraftServer server,
            ServerConfig initial,
            MemoryStore memory,
            TranscriptStore transcripts,
            CompanionProfileRepository profiles,
            Supplier<ServerSettings> settings,
            SkillService skills,
            GoalService goals,
            TradeStore trading,
            PlaceStore places,
            PlaceService placeService,
            PlacedService placedService,
            ResourceCandidates resources,
            dev.friendai.agent.autonomy.FreeTimeService freeTimeService,
            dev.friendai.agent.routine.RoutineRepository routineRepository,
            dev.friendai.features.trading.minecraft.tool.TradingToolAccess tradingToolAccess,
            TrustAccess trustAccess,
            dev.friendai.features.knowledge.search.SearchHintStore searchHints,
            dev.friendai.features.inventory.minecraft.storage.StorageIndexService storage,
            dev.friendai.foundation.diagnostics.LogSink fileLog) {
        this.server = server;
        this.scheduler = new ServerBrainScheduler(server);
        this.memory = memory;
        this.goalOutcomes = new GoalOutcomeRecorder(() -> config, owner -> this.memory.book(owner));
        this.ownerSkills = new OwnerSkillTools(
                skills,
                () -> this.config,
                owner -> {
                    CompanionSession session = sessions.get(owner);
                    return session == null ? dev.friendai.agent.turn.SkillTurnSession.NONE : session.skillSession();
                },
                owner -> {
                    CompanionSession session = sessions.get(owner);
                    return session == null ? null : session.teachingContext();
                },
                this::post,
                goalOutcomes,
                gateways.redactor());
        this.transcripts = transcripts;
        this.profiles = profiles;
        this.settings = settings;
        this.skills = skills;
        this.goals = goals;
        this.trading = trading;
        this.places = places;
        this.placeService = placeService;
        this.placedService = placedService;
        this.freeTimeService = freeTimeService;
        this.searchHints = searchHints;
        this.perceptionContext = () -> new PerceptionContext(resources, settings.get(), freeTimeService);
        this.debug = new DebugService(
                gateways.redactor(),
                System::currentTimeMillis,
                () -> config == null
                        ? dev.friendai.foundation.diagnostics.LogSettings.off()
                        : config.logging.toSettings(),
                fileLog);
        if (fileLog instanceof dev.friendai.debug.LogWriterService writer) {
            writer.useSequenceSource(debug.pipeline()::reserveSequence);
        }
        this.planners = new PlannerAdapter(scheduler, debug, gateways, () -> this.config, settings);
        MemoryAccess memoryAccess = new MemoryAccess() {
            @Override
            public boolean enabled() {
                return config != null && config.memory.enabled;
            }

            @Override
            public MemoryActions actions(CompanionEntity companion, Caller caller) {
                UUID owner = companion.ownerUuid();
                MemoryLimits limits = config == null ? MemoryLimits.DEFAULTS : config.memory.limits();
                return new MemoryActions(
                        memory.book(owner),
                        owner,
                        caller,
                        limits,
                        System.currentTimeMillis(),
                        name -> {
                            if (!(companion.level() instanceof ServerLevel level) || level.getServer() == null)
                                return Optional.empty();
                            for (var player : level.getServer().getPlayerList().getPlayers()) {
                                String playerName = player.getName().getString();
                                if (playerName != null && playerName.equalsIgnoreCase(name))
                                    return Optional.of(new PlayerRef(player.getUUID(), playerName));
                            }
                            return Optional.empty();
                        },
                        gateways.redactor());
            }
        };
        SelfAccess selfAccess = new SelfAccess() {
            @Override
            public boolean enabled() {
                return config != null && config.memory.enabled;
            }

            @Override
            public DebugLog log(UUID owner) {
                return debug.logOf(owner);
            }

            @Override
            public java.nio.file.Path logRoot(UUID owner) {
                return logRootFor(owner);
            }

            @Override
            public TranscriptBook transcript(UUID owner) {
                return transcripts.book(owner);
            }

            @Override
            public TranscriptLimits transcriptLimits() {
                return config.memory.transcriptLimits();
            }

            @Override
            public MemoryBook book(UUID owner) {
                return memory.book(owner);
            }

            @Override
            public MemoryLimits memoryLimits() {
                return config.memory.limits();
            }

            @Override
            public int promptBudget() {
                return config.agent.promptBudget;
            }

            @Override
            public int compactAtPercent() {
                return config.memory.compactAtPercent;
            }

            @Override
            public boolean compactionEnabled() {
                return config.memory.compactionEnabled;
            }

            @Override
            public UnaryOperator<String> redactor() {
                return gateways.redactor();
            }

            @Override
            public long now() {
                return System.currentTimeMillis();
            }
        };
        FriendaiTools.Builtins builtins = FriendaiTools.build(
                () -> settings.get().tasks().mineSearchRadius(),
                () -> settings.get().tasks().treeSearchRadius(),
                new ToolDependencies(
                        memoryAccess,
                        profiles,
                        companion -> perceptionContext.get(),
                        companion -> resources,
                        tradingToolAccess,
                        this,
                        this,
                        companion -> this,
                        companion -> trustAccess,
                        companion -> freeTime(),
                        this::searchHintLine,
                        placeService,
                        placedService,
                        selfAccess,
                        storage,
                        companion -> routines(),
                        new dev.friendai.server.agent.coordination.CoordinationToolAccess(server),
                        companion -> currentOrderText(companion)),
                () -> settings.get().tasks().mineCollectDrops(),
                () -> settings.get().tasks().fellCollectDrops());
        this.tools = builtins.registry();
        this.toolCatalog = builtins.catalog();
        this.restorableTaskNames = builtins.restorableTaskNames();
        this.planTools = builtins.plannable();
        this.taskTools = builtins.taskTools();
        this.plannersFacade = new PlannerFacade(
                server,
                () -> this.config,
                skills,
                planners,
                debug,
                this.perceptionContext,
                taskTools,
                planTools,
                places,
                goals,
                freeTimeService,
                tools,
                this::session,
                this::currentCaller,
                this);
        this.freeTime = new FreeTimeDriver(
                server, this, () -> this.config, settings, freeTimeService, places, placeService, taskTools, planTools);
        this.routines = new RoutineDriver(server, this, () -> this.config, routineRepository, planTools);
        this.idleTick = new AgentIdleTick(
                server,
                () -> this.config,
                routines,
                freeTime,
                goals,
                this::entryFor,
                owner -> sessions.get(owner),
                sessions::snapshot,
                this::post);
        reload(initial);
        emitStreamStart(fileLog instanceof dev.friendai.debug.LogWriterService writer ? writer.boot() : "");
    }
    /** Free time: the companion working on its own. */
    public FreeTimeDriver freeTime() {
        return freeTime;
    }

    /** The owner's one recurring routine. */
    public RoutineDriver routines() {
        return routines;
    }

    /** Records a direct, translated chat line in the same bounded log as brain deliveries. */
    void logDirectDelivery(UUID owner, String translationKey) {
        // The pipeline feeds the same ring from the record below, so the line is added once.
        CompanionSession session = session(owner);
        CompanionEntity companion = session.companion();
        debug.pipeline()
                .emit(new dev.friendai.foundation.diagnostics.LogRecord(
                        0L,
                        0L,
                        dev.friendai.foundation.diagnostics.LogLevel.INFO,
                        dev.friendai.foundation.diagnostics.LogCategory.BRAIN,
                        LogKind.ASSISTANT,
                        dev.friendai.foundation.diagnostics.LogEvents.ASSISTANT_DIRECT,
                        owner,
                        companion == null ? null : companion.getUUID(),
                        session.logSession(),
                        0L,
                        0L,
                        0L,
                        0L,
                        "",
                        0L,
                        -1L,
                        "direct delivery: " + translationKey,
                        java.util.Map.of("key", translationKey),
                        null));
    }

    /** The durable log id of the owner's current session; empty before the brain attaches. */
    public String logSession(UUID owner) {
        return session(owner).logSession();
    }

    /** Emits a free-time record through the same durable pipeline as task records. */
    public void logFreeTime(dev.friendai.foundation.diagnostics.LogRecord record) {
        debug.pipeline().emit(record);
    }

    /**
     * Emits one planner record for a consultation the server drives itself — a free-time shift — through the same
     * durable pipeline as the brain's own planner records.
     */
    public void logPlanner(UUID owner, PlannerAttempt attempt) {
        if (attempt == null) return;
        String logSession = session(owner).logSession();
        debug.pipeline()
                .emit(DebugLogObserver.plannerRecord(
                        owner,
                        CompanionManager.get(server)
                                .find(owner)
                                .map(CompanionEntity::getUUID)
                                .orElse(null),
                        logSession,
                        logSession,
                        0L,
                        0L,
                        attempt));
    }

    Supplier<PerceptionContext> perceptionContext() {
        return perceptionContext;
    }

    /** One planner input builder for this owner's live companion; both the brain and free time ask it. */
    PlannerInputFactory plannerInputs(UUID owner, CompanionEntity companion) {
        return plannersFacade.inputs(owner, companion);
    }
    /** Asks the owner's planner (or its test override) for a plan; may complete on any thread. */
    CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
            UUID owner, dev.friendai.agent.plan.PlannerInput input) {
        return plannersFacade.propose(owner, input);
    }

    CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
            UUID owner, dev.friendai.agent.plan.PlannerInput input, boolean autonomous) {
        return plannersFacade.propose(owner, input, autonomous);
    }

    CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
            UUID owner, dev.friendai.agent.plan.PlannerInput input, BooleanSupplier cancelled) {
        return plannersFacade.propose(owner, input, cancelled);
    }

    CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
            UUID owner, dev.friendai.agent.plan.PlannerInput input, boolean autonomous, BooleanSupplier cancelled) {
        return plannersFacade.propose(owner, input, autonomous, cancelled);
    }
    /** Creates the owner's brain if it does not exist yet, so its task listener is installed. */
    void ensureBrain(UUID owner) {
        entryFor(owner);
    }
    /** Runs on the server thread, the way late brain work hops back. */
    void onServerThread(Runnable task) {
        scheduler.execute(task);
    }
    /** Rebuilds the LLM client from the config. A broken profile gives a gateway that reports the problem. */
    public void reload(ServerConfig cfg) {
        this.config = cfg;
        gateways.reload(cfg);
    }
    /** Test hook: use this planner instead of the model-backed one for one owner. */
    public void setPlannerOverride(UUID owner, dev.friendai.agent.plan.Planner planner) {
        plannersFacade.setOverride(owner, planner);
    }
    /** The effective model used for plan drafting, after unknown or unusable profiles fall back. */
    public String plannerModel() {
        return plannersFacade.model();
    }
    /** Adds an operator-only planner lifecycle entry. Call on the server thread. */
    public void plannerDebug(UUID owner, String text) {
        plannersFacade.debugLog(owner, text);
    }

    /** Masks every configured secret; applied to text read back out of stored records. */
    public UnaryOperator<String> redactor() {
        return gateways.redactor();
    }

    public String activeProvider() {
        return gateways.activeProvider();
    }

    public boolean modelUsable() {
        return gateways.usable();
    }

    public String activeModel() {
        return gateways.activeModel();
    }
    /** Test hook: use this gateway instead of the configured one for one owner. */
    public void setGatewayOverride(UUID owner, LlmGateway gateway) {
        session(owner).gatewayOverride(gateway);
    }
    /** Test hook: wrap the speaker of one owner's brain. Must be set before the brain is created. */
    public void setSpeakerWrapper(UUID owner, UnaryOperator<Speaker> wrapper) {
        session(owner).speakerWrapper(wrapper);
    }

    public Optional<CompanionBrain> brainOf(UUID owner) {
        return Optional.ofNullable(sessions.get(owner)).map(CompanionSession::brain);
    }

    public Optional<CompanionSession> find(UUID owner) {
        return Optional.ofNullable(sessions.get(owner));
    }

    public DebugService debug() {
        return debug;
    }

    public List<String> toolNames() {
        return tools.specs().stream().map(ToolSpec::name).toList();
    }

    public List<String> toolNames(AccessLevel access) {
        return tools.specs(access).stream().map(ToolSpec::name).toList();
    }

    public List<ToolRegistry.Registration> toolRegistrations() {
        return tools.registrations();
    }

    public List<dev.friendai.agent.tools.ToolMeta> toolMetadata() {
        return toolCatalog.all();
    }
    /** The system prompt the owner's next LLM request would carry; empty if they have no companion. */
    public Optional<String> currentPrompt(UUID owner) {
        return entryFor(owner).map(session -> session.brain().currentSystemPrompt());
    }
    /** Runs a tool by hand, as if the model had called it. Never throws. */
    public ToolResult runTool(UUID owner, String name, String argsJson) {
        Optional<CompanionEntity> companion = CompanionManager.get(server).find(owner);
        if (companion.isEmpty()) {
            return ToolResult.error("No companion");
        }
        entryFor(owner);
        DebugLog log = debug.logOf(owner);
        log.add(LogKind.MANUAL, "run " + name + " " + argsJson);
        JsonObject args = null;
        try {
            JsonElement parsed = JsonParser.parseString(argsJson);
            args = parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            // stays null: the registry reports invalid JSON arguments
        }
        // A manual run acts for the owner, with the owner's identity, so owner-scoped records resolve correctly.
        ToolResult result = tools.bind(companion.get())
                .execute(new ToolCall("manual", name, args, argsJson, null), new Caller(owner, "", AccessLevel.OWNER));
        log.add(LogKind.MANUAL, "result: " + (result.error() ? "ERROR " : "") + result.content());
        return result;
    }

    /** Runs a direct tool call using its caller's actual access. */
    public ToolResult runTool(UUID owner, ToolCall call, Caller caller) {
        return runTool(owner, call, caller, null);
    }

    /** Runs a native order and tracks the task for the requester's follow-up. */
    public ToolResult runTool(UUID owner, ToolCall call, Caller caller, BrainEvent.Source source) {
        Optional<CompanionEntity> companion = CompanionManager.get(server).find(owner);
        if (companion.isEmpty()) {
            return ToolResult.error("No companion");
        }
        entryFor(owner);
        DebugLog log = debug.logOf(owner);
        log.add(LogKind.MANUAL, "local " + call.name() + " " + call.rawArguments());
        var coordinator = companion.get().executionCoordinator();
        int previousTaskId = coordinator.currentId();
        var bound = tools.bind(companion.get());
        ToolResult result = (source == null ? bound : endsFreeTime(owner, bound)).execute(call, caller);
        if (source != null && !result.error()) {
            if (coordinator.currentId() != previousTaskId && call.name().equals(coordinator.currentToolName())) {
                session(owner).trackLocalTask(coordinator.currentId(), caller, source);
            }
        }
        log.add(LogKind.MANUAL, "result: " + (result.error() ? "ERROR " : "") + result.content());
        return result;
    }

    /** A native order is part of the next conversation even though it never opened a provider turn. */
    public void recordLocalExchange(UUID owner, BrainEvent.PlayerSaid order, AccessLevel level, String reply) {
        session(owner).resetNudgeStreak();
        if (owner.equals(order.playerUuid())) {
            freeTime.ownerActivity(owner, FreeTimeDriver.now());
        }
        entryFor(owner).ifPresent(session -> session.brain().recordLocalExchange(order, level, reply));
    }

    private void reportLocalOutcome(
            CompanionSession session,
            CompanionSpeaker speaker,
            CompanionSession.LocalTask local,
            String tool,
            TaskDisposition disposition,
            String summary) {
        if (disposition == TaskDisposition.SUCCESS
                || currentCaller(session.owner(), local.requester()).access() != local.access()) {
            return;
        }
        String detail =
                gateways.redactor().apply(summary == null ? "" : summary).strip();
        if (detail.length() > 160) detail = detail.substring(0, 160);
        session.brain()
                .recordLocalOutcome(
                        new BrainEvent.LocalOutcome(local.requester(), local.access(), tool, disposition, detail));
        // A Stop or a replacement already acknowledges the change itself. Only an actual failure needs new speech.
        if (disposition.failure()) {
            ServerPlayer requester = server.getPlayerList().getPlayer(local.requester());
            if (requester != null) {
                speaker.reportLocalMoveFailure(requester, local.source() == BrainEvent.Source.VOICE);
            }
        }
    }

    /** Posts a chat-style message to the owner's brain. False if they have no companion. */
    public boolean sendMessage(UUID owner, String playerName, String text) {
        if (entryFor(owner).isEmpty()) {
            return false;
        }
        post(owner, new BrainEvent.PlayerSaid(owner, playerName, text, BrainEvent.Source.CHAT));
        return true;
    }

    public void post(UUID owner, BrainEvent event) {
        if (event instanceof BrainEvent.PlayerSaid said) {
            session(owner).resetNudgeStreak();
            if (owner.equals(said.playerUuid())) {
                freeTime.ownerActivity(owner, FreeTimeDriver.now());
                session(owner)
                        .profileObserver()
                        .observe(
                                said.playerName(),
                                said.text(),
                                config != null && config.memory.enabled,
                                config == null ? MemoryLimits.DEFAULTS : config.memory.limits(),
                                System.currentTimeMillis());
            }
        }
        entryFor(owner).ifPresent(session -> session.brain().post(event));
    }

    public boolean trySocialOpening(
            UUID owner,
            BrainEvent.SocialOpening opening,
            java.util.function.BooleanSupplier mayDeliver,
            java.util.function.Consumer<String> delivered) {
        return trySocialOpening(owner, opening, mayDeliver, delivered, null);
    }

    public boolean trySocialOpening(
            UUID owner,
            BrainEvent.SocialOpening opening,
            java.util.function.BooleanSupplier mayDeliver,
            java.util.function.Consumer<String> delivered,
            Runnable silent) {
        return entryFor(owner)
                .map(session -> {
                    LlmGateway gateway = opening.coach()
                            ? gateways.coach(session)
                            : session.gatewayOverride() == null
                                    ? gateways.dialogue(session)
                                    : session.gatewayOverride();
                    // A look has no canned fallback line, so without a model it would only spend the cadence.
                    if (opening.coach() && gateway == null) return false;
                    return session.brain().trySocialOpening(opening, gateway, mayDeliver, delivered, silent);
                })
                .orElse(false);
    }

    /**
     * Tells the owner, in words only and privately, about a place the companion wrote down on its own. The dialogue
     * profile answers when there is one; otherwise the work profile does, still without any tool, because the line is
     * worded by a model and a server without a dialogue profile has no other. A scripted session keeps its script.
     */
    public boolean tryPlaceNotice(
            UUID owner,
            BrainEvent.SocialOpening opening,
            java.util.function.BooleanSupplier mayDeliver,
            java.util.function.Consumer<String> delivered) {
        return entryFor(owner)
                .map(session -> {
                    LlmGateway gateway =
                            Optional.ofNullable(gateways.dialogue(session)).orElseGet(() -> gateways.main(session));
                    return session.brain().trySocialOpening(opening, gateway, mayDeliver, delivered);
                })
                .orElse(false);
    }

    private CompanionSession session(UUID owner) {
        return sessions.getOrCreate(owner, id -> new CompanionSession(id, memory.book(id)));
    }

    private Optional<CompanionSession> entryFor(UUID owner) {
        if (!acceptingWork) return Optional.empty();
        CompanionSession session = session(owner);
        Optional<CompanionEntity> companion = CompanionManager.get(server).find(owner);
        if (companion.isEmpty()) {
            return Optional.empty();
        }
        if (session.brain() == null || session.companion() != companion.get()) {
            if (session.brain() != null) session.invalidateBrain();
            create(session, companion.get());
        }
        return Optional.of(session);
    }

    public dev.friendai.agent.turn.SkillTurnSession skillSession(UUID owner) {
        return ownerSkills.turn(owner);
    }

    public dev.friendai.foundation.teaching.TeachingContext teachingContext(UUID owner) {
        return ownerSkills.teachingContext(owner);
    }

    public void skillOutcome(
            UUID owner, String id, dev.friendai.foundation.teaching.TeachingContext.OutcomeKind kind, String summary) {
        ownerSkills.outcome(owner, id, kind, summary);
    }

    @Override
    public dev.friendai.agent.goal.GoalService goals(ServerLevel level) {
        if (level.getServer() != server) throw new IllegalArgumentException("goal access belongs to another server");
        return goals;
    }

    @Override
    public void goalOutcome(ServerLevel level, UUID owner, GoalBoard.Finished outcome) {
        if (level.getServer() != server) {
            return;
        }
        var goal = outcome.goal();
        boolean abandoned = goal.status() == GoalStatus.ABANDONED;
        ownerSkills.outcome(
                owner,
                "goal:" + goal.id(),
                abandoned ? OutcomeKind.GOAL_FAILURE : OutcomeKind.GOAL_SUCCESS,
                goal.text(),
                abandoned ? outcome.reason() : "");
    }

    @Override
    public ToolResult request(UUID owner, String id) {
        return ownerSkills.request(owner, id);
    }

    @Override
    public ToolResult list(UUID owner, int page) {
        return ownerSkills.list(owner, page);
    }

    @Override
    public ToolResult help() {
        return ownerSkills.help();
    }

    @Override
    public ToolResult teach(UUID owner, Caller caller, JsonObject args) {
        return ownerSkills.teach(owner, caller, args);
    }

    /** Stops the owner's current work and model turn from chat, voice, the menu or the command. */
    public void stopByOwner(CompanionEntity companion, String reason) {
        UUID owner = companion.ownerUuid();
        // Release the shift before stopping its task so it is not reported as a failed shift.
        freeTime.stop(owner, reason);
        var coordinator = companion.executionCoordinator();
        coordinator.markStoppedByOrder();
        coordinator.stop(reason);
        cancel(owner);
    }

    public void cancel(UUID owner) {
        CompanionSession session = sessions.get(owner);
        if (session != null && session.brain() != null) session.brain().cancel();
    }

    /** The owner's companion is gone (death, dismissal, unload): drop its brain and any planner answer for it. */
    public void onCompanionRemoved(UUID owner) {
        CompanionSession session = sessions.get(owner);
        if (session != null) session.invalidateBrain();
        freeTime.onCompanionInvalidated(owner);
    }

    /** Invalidates entity-bound work before a replacement companion receives a new session brain. */
    public void onEntityReplaced(UUID owner) {
        onCompanionRemoved(owner);
    }

    /** The owner left the game: keep the task (a build can resume), but make no progress while they are away. */
    public void onOwnerLeft(UUID owner) {
        cancel(owner);
        // The checkability view describes one turn's reading of the goal board; a later join captures it again.
        // The collected facts and the session itself stay: the session's task-event sink is what routes an
        // offline free-time result to the driver, and a goal's evidence must survive a logout.
        goalOutcomes.forget(owner);
        CompanionManager.get(server).find(owner).ifPresent(c -> {
            if (c.creativeMode()) c.executionCoordinator().cancelForCapabilityChange();
            c.executionCoordinator().suspend();
        });
    }

    /** The owner came back to a still-loaded companion. */
    public void onOwnerJoined(UUID owner) {
        CompanionManager.get(server)
                .find(owner)
                .ifPresent(c -> c.executionCoordinator().resume());
    }

    public TaskRestoreRegistry taskRestoreRegistry() {
        return new TaskRestoreRegistry(taskTools, planTools, restorableTaskNames, settings, this::currentCaller);
    }

    /** Installs event routing before TaskPersistenceCoordinator publishes any restore notices. */
    public void prepareForTaskRestore(CompanionEntity companion) {
        if (companion.ownerUuid() != null) entryFor(companion.ownerUuid());
    }

    /**
     * The owner's trust book changed: every job admitted under the old grant is rechecked against the live book, so a
     * revoked player's running, frozen or restored order stops instead of finishing with authority it no longer has.
     */
    public void authorityChanged(UUID owner) {
        CompanionManager.get(server)
                .find(owner)
                .ifPresent(companion -> companion.executionCoordinator().revalidateAuthority());
    }

    /** Reconstructs a caller from current owner/trust data; queue saves never carry an access level. */
    private Caller currentCaller(UUID owner, UUID principal) {
        if (principal == null) return new Caller(null, "", AccessLevel.GUEST);
        AccessLevel access = principal.equals(owner)
                ? AccessLevel.OWNER
                : owner != null && memory.book(owner).isTrusted(principal) ? AccessLevel.TRUSTED : AccessLevel.GUEST;
        return new Caller(principal, "", access);
    }

    @Override
    public Caller currentCaller(CompanionEntity companion, UUID principal) {
        return currentCaller(companion.ownerUuid(), principal);
    }

    /** The phrase the owner used in the active player turn; empty when the turn is an event or a panel edit. */
    public String currentOrderText(CompanionEntity companion) {
        UUID owner = companion == null ? null : companion.ownerUuid();
        CompanionSession session = owner == null ? null : sessions.get(owner);
        return session == null || session.brain() == null ? "" : session.brain().currentPlayerText();
    }

    @Override
    public void goalCreated(CompanionEntity companion, Goal goal) {
        UUID owner = companion.ownerUuid();
        CompanionSession session = sessions.get(owner);
        if (session == null || session.brain() == null) return;
        long turn = session.brain().playerTurnId(owner);
        if (turn > 0) session.noteCreatedGoal(turn, goal.id());
    }

    @Override
    public Optional<String> rejectExistingPlan(CompanionEntity companion, UUID owner, long planId, String objective) {
        var board = goals.board(owner);
        if (board.all().stream().anyMatch(goal -> goal.planId() == planId)) {
            return Optional.of("the plan already serves a goal");
        }
        var queue = companion.executionCoordinator().queue();
        var plan = queue.plan(planId).orElse(null);
        if (plan == null) return Optional.of("the requested plan is no longer queued");
        var jobs = queue.jobsOfPlan(planId);
        if (jobs.stream().anyMatch(job -> !owner.equals(job.principal()))
                || (plan.definition() != null && !planOwnedBy(plan.definition().nodes(), owner))
                || (jobs.isEmpty() && plan.definition() == null)) {
            return Optional.of("the requested plan is not owned by the goal owner");
        }
        if (!plan.goal().strip().equalsIgnoreCase(objective.strip())) {
            return Optional.of("the plan objective does not match this goal");
        }
        return Optional.empty();
    }

    private static boolean planOwnedBy(List<PlanNode> nodes, UUID owner) {
        return nodes.stream().allMatch(node -> switch (node) {
            case PlanNode.Action action -> owner.equals(action.step().principal());
            case PlanNode.Conditional branch ->
                planOwnedBy(branch.thenNodes(), owner) && planOwnedBy(branch.elseNodes(), owner);
            case PlanNode.Repeat repeat -> planOwnedBy(repeat.body(), owner);
        });
    }

    @Override
    public Optional<Goal> goalForPlan(CompanionEntity companion, Caller caller, Long goalId) {
        UUID owner = companion.ownerUuid();
        if (owner == null || !owner.equals(caller.uuid())) {
            if (goalId != null) throw new IllegalArgumentException("only the owner may link a goal");
            return Optional.empty();
        }
        if (goalId == null) {
            CompanionSession session = sessions.get(owner);
            if (session == null || session.brain() == null) return Optional.empty();
            long sameTurnGoal = session.goalCreatedInTurn(session.brain().playerTurnId(owner));
            if (sameTurnGoal == 0) return Optional.empty();
            goalId = sameTurnGoal;
        }
        var goal = goals.board(owner).find(goalId).orElse(null);
        // A link to a plan that is no longer queued names work that ended without this session seeing its boundary
        // (a restart archived it, a capability change cleared the queue); the goal may take the next plan, whose
        // link replaces the stale id.
        boolean linkedPlanStillQueued = goal != null
                && goal.planId() != 0
                && companion.executionCoordinator().queue().plan(goal.planId()).isPresent();
        if (goal == null || goal.status() != GoalStatus.ACTIVE || linkedPlanStillQueued) {
            throw new IllegalArgumentException("the requested goal is unavailable or already has a plan");
        }
        return Optional.of(goal);
    }

    @Override
    public void onPlanQueued(CompanionEntity companion) {
        retainReferencedGoals(companion);
    }

    @Override
    public void linkPlan(CompanionEntity companion, long planId, Goal snapshot) {
        UUID owner = companion.ownerUuid();
        var board = goals.board(owner);
        if (board.find(snapshot.id()).filter(snapshot::equals).isEmpty()) {
            throw new IllegalArgumentException("the goal changed before the plan could be linked");
        }
        board.linkPlan(snapshot.id(), planId);
        goals.save(owner);
    }

    @Override
    public java.util.Optional<OrderIntent> orderForNewPlan(
            CompanionEntity companion,
            Caller caller,
            java.util.Optional<Goal> linked,
            String objective,
            dev.friendai.execution.queue.PlanDefinition plan) {
        // A linked goal's own stored order is the contract; a goal that carried none measures nothing.
        if (linked.isPresent())
            return java.util.Optional.of(
                    linked.get().intent().withBuildSites(dev.friendai.agent.goal.GoalCoverage.sitesOf(plan)));
        // Without a goal the order is the line the owner just spoke, or - when no player turn is live, as for a menu
        // request or a restored session - the plan's own objective. A trusted guest's plan answers somebody else's
        // order, so it is measured against nothing.
        if (companion == null || caller == null || caller.access() != AccessLevel.OWNER) {
            return java.util.Optional.empty();
        }
        String text = currentOrderText(companion);
        if (text.isBlank()) text = objective;
        return text == null || text.isBlank()
                ? java.util.Optional.empty()
                : java.util.Optional.of(
                        OrderIntent.parse(text).withBuildSites(dev.friendai.agent.goal.GoalCoverage.sitesOf(plan)));
    }

    /**
     * Keeps the finished goal records that queued work still names, and drops the history beyond the board's own
     * bound once nothing refers to it. Called wherever a plan enters or leaves the queue: a held dependent step's
     * {@code goal_met} guard must keep answering after the goal settled, and must stop holding a record once its own
     * plan is gone.
     */
    public void retainReferencedGoals(CompanionEntity companion) {
        UUID owner = companion.ownerUuid();
        if (owner == null) return;
        var board = goals.board(owner);
        var referenced = companion.executionCoordinator().queue().referencedGoalIds();
        if (board.finished().isEmpty() && referenced.isEmpty()) return;
        board.releaseFinished(referenced);
        goals.save(owner);
    }

    /**
     * A plan ended, so the goal it served is free to accept the next one. Called after the terminal event's facts,
     * which charge a failed attempt to the goal through that same link.
     */
    private void releaseEndedPlan(UUID owner, long planId) {
        var board = goals.board(owner);
        if (board.all().stream().noneMatch(goal -> goal.planId() == planId)) return;
        board.releasePlan(planId);
        goals.save(owner);
    }

    private String searchHintLine(CompanionEntity companion) {
        if (companion.ownerUuid() == null || companion.level().getServer() != server) return "";
        long now = server.overworld().getGameTime();
        return searchHints
                .get(companion.ownerUuid(), now)
                .map(hint -> "\nsearch hint: " + hint.describe(now))
                .orElse("\nsearch hint: none");
    }

    public void tick() {
        scheduler.tick();
        idleTick.tick();
    }

    /** Cancels in-flight model work while the server and its owner-thread state are still available. */
    public void stopAcceptingWork() {
        if (!acceptingWork) return;
        acceptingWork = false;
        freeTime.close();
        for (CompanionSession session : sessions.snapshot()) session.invalidateBrain();
        invalidateTradingAuthorities("server stopping");
    }

    /** Whether this runtime still accepts new work; a late planner answer checks it before applying anything. */
    boolean acceptingWork() {
        return acceptingWork;
    }

    @Override
    public void close() {
        stopAcceptingWork();
        sessions.clear();
    }

    /** Announces the server stream once: boot, scope and the versions an investigator correlates files with. */
    private void emitStreamStart(String boot) {
        java.util.Map<String, String> data = new java.util.LinkedHashMap<>();
        if (!boot.isBlank()) data.put("boot", boot);
        data.put("scope", "server");
        data.put("mod", modVersion());
        debug.pipeline()
                .emit(new dev.friendai.foundation.diagnostics.LogRecord(
                        0L,
                        0L,
                        dev.friendai.foundation.diagnostics.LogLevel.INFO,
                        dev.friendai.foundation.diagnostics.LogCategory.SERVER,
                        null,
                        dev.friendai.foundation.diagnostics.LogEvents.STREAM_START,
                        null,
                        null,
                        "",
                        0L,
                        0L,
                        0L,
                        0L,
                        "",
                        0L,
                        -1L,
                        "server stream started",
                        data,
                        null));
    }

    private static String modVersion() {
        try {
            return net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getModContainer("friendai")
                    .map(container -> container.getMetadata().getVersion().getFriendlyString())
                    .orElse("");
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    /** An owner's stop or follow order also ends free time: both mean "leave your own work". */
    private dev.friendai.execution.tool.ToolExecutor endsFreeTime(
            UUID owner, dev.friendai.execution.tool.ToolExecutor inner) {
        return new dev.friendai.execution.tool.ToolExecutor() {
            @Override
            public List<ToolSpec> specs(AccessLevel access) {
                return inner.specs(access);
            }

            @Override
            public ToolResult execute(ToolCall call, Caller caller) {
                Optional<String> refused = freeTime.refusalDuringShift(owner, call.name());
                if (refused.isEmpty()) {
                    refused = freeTime.refusalDuringChoice(owner, call.name());
                }
                if (refused.isPresent()) {
                    return ToolResult.error(refused.get());
                }
                if (caller != null
                        && caller.access() == AccessLevel.OWNER
                        && ("stop".equals(call.name()) || "follow_player".equals(call.name()))) {
                    // End free time first, so its plan is released, not recorded as a failed shift.
                    freeTime.stop(owner, "owner asked to " + call.name().replace('_', ' '));
                }
                return inner.execute(call, caller);
            }
        };
    }

    /**
     * The continuity block for one owner turn: a milestone, the active project, a known place, the last verified
     * outcome and a remembered preference, each only when it already exists. Empty for anyone but the owner, so a
     * trusted player or guest never reads the owner's history.
     */
    private String continuity(UUID owner, CompanionSession session, Caller caller) {
        if (caller.access() != AccessLevel.OWNER || !owner.equals(caller.uuid())) {
            return "";
        }
        MemoryBook book = memory.book(owner);
        var primary = goals.board(owner).primary();
        return ContinuityPrompt.render(
                book.journal(owner),
                primary.map(dev.friendai.agent.goal.Goal::text).orElse(""),
                config.places.enabled ? places.book(owner).all() : List.of(),
                // The last line only quotes work the active goal itself verified; another order's delivery would
                // read as stock this one may count on.
                session.verifiedFacts(
                        primary.map(dev.friendai.agent.goal.Goal::id).orElse(0L),
                        primary.map(dev.friendai.agent.goal.Goal::planId).orElse(0L),
                        server.getTickCount()),
                config.memory.enabled ? book.facts(Subject.player(owner)) : List.of());
    }

    /** Every tool a queued plan can run, both branches of a condition and every repeat body included. */
    private static List<String> toolsOf(PlanRecord plan) {
        List<String> tools = new ArrayList<>();
        if (plan.definition() != null) {
            collectTools(plan.definition().nodes(), tools);
        }
        return tools;
    }

    private static void collectTools(List<PlanNode> nodes, List<String> tools) {
        for (PlanNode node : nodes) {
            if (node instanceof PlanNode.Action action) {
                tools.add(action.step().tool());
            } else if (node instanceof PlanNode.Conditional conditional) {
                collectTools(conditional.thenNodes(), tools);
                collectTools(conditional.elseNodes(), tools);
            } else {
                collectTools(((PlanNode.Repeat) node).body(), tools);
            }
        }
    }

    /**
     * The delivered lines a recreated conversation may start from: this caller's own rows in the owner's transcript,
     * newest first, inside the transcript's retention window. The transcript's own policy decides visibility — the
     * owner reads everything, a trusted player their own rows, a guest nothing — and this method narrows every
     * caller to their own UUID, so one principal's text never enters another principal's history. The transcript is
     * per world, so another world has nothing to restore.
     */
    private List<Message> recentConversation(UUID owner, Caller caller, int limit) {
        return recentConversation(owner, caller, limit, false);
    }

    private List<Message> recentConversation(UUID owner, Caller caller, int limit, boolean privateTurn) {
        if (caller == null || caller.uuid() == null || config == null || limit < 1) {
            return List.of();
        }
        if (!TranscriptPolicy.canRead(owner, caller, caller.uuid())) {
            return List.of();
        }
        TranscriptLimits limits = config.memory.transcriptLimits();
        long now = System.currentTimeMillis();
        long since = limits.retentionMillis() > 0 ? now - limits.retentionMillis() : 0L;
        List<TranscriptEntry> rows = transcripts.book(owner).query(caller.uuid(), since, 0, limit, true);
        return RecentConversation.messages(rows, limit, privateTurn);
    }

    /** The memory block, the continuity block and the tone line, each only when it has text. */
    private static String joinBlocks(String... blocks) {
        StringBuilder out = new StringBuilder();
        for (String block : blocks) {
            if (block == null || block.isBlank()) {
                continue;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(block);
        }
        return out.toString();
    }

    private CompanionSession create(CompanionSession session, CompanionEntity companion) {
        UUID owner = session.owner();
        CompanionSpeaker speaker = new CompanionSpeaker(
                server,
                owner,
                () -> companion.getName().getString(),
                () -> config.chat.maxReplyChars,
                companion::setThinking,
                companion::getUUID,
                () -> config.chat.nearbyRadius());
        // With the owner away (free time can keep working) the companion has nobody to talk to.
        Speaker effective = session.speakerWrapper()
                .apply(new dev.friendai.agent.turn.OwnerPresentSpeaker(
                        speaker, () -> companion.owner().isPresent()));
        String logSession = Long.toString(System.currentTimeMillis(), 36);
        session.logSession(logSession);
        DebugLogObserver debugObserver =
                new DebugLogObserver(owner, companion.getUUID(), logSession, debug.pipeline(), logSession);
        // One retrieval cache per companion session, owned there and subscribed to the memory book: a session belongs
        // to one owner, so a slot built for one principal can never be published into another one, and a fact edit
        // empties the affected vectors at the mutation instead of on that principal's next prompt.
        RetrievalCache retrievalCache = session.retrievalCache();
        CompanionBrain brain = new CompanionBrain(
                () -> new Persona(
                        companion.getName().getString(),
                        profiles.profile(owner).description().summary().isEmpty()
                                ? config.companion.description
                                : profiles.profile(owner).description().summary(),
                        config.companion.language,
                        memory.book(owner).ownerLanguage(owner).orElse(null),
                        config.companion.hintLanguage),
                () -> new BrainSettings(
                        config.brain.maxToolStepsPerTurn,
                        config.brain.historyMessages,
                        config.brain.cooldownMs,
                        config.chat.guestCooldownMs),
                () -> gateways.main(session),
                new DiagnosticToolExecutor(
                        endsFreeTime(owner, tools.bind(companion)), debugObserver, companion.executionCoordinator()),
                new CompanionPerception(companion, perceptionContext),
                effective,
                scheduler,
                AccessResolver.of(owner, p -> memory.book(owner).isTrusted(p)),
                new MemorySource() {
                    @Override
                    public String describe(Caller caller) {
                        return describe(caller, "");
                    }

                    @Override
                    public String describe(Caller caller, String playerText) {
                        if (!config.memory.enabled) {
                            return "";
                        }
                        MemoryBook book = memory.book(owner);
                        MemoryRetrieval.Result retrieved = MemoryRetrieval.lookup(
                                book,
                                owner,
                                caller,
                                playerText,
                                config.memory.retrievalSettings(),
                                retrievalCache,
                                gateways.redactor());
                        String memoryText = retrieved.text();
                        if (memoryText.isEmpty()) {
                            // Off, no backend or a stale index still renders the ordinary bounded book. A working
                            // index with no match does not: ranking an unrelated line against the whole book is
                            // exactly how old facts used to fill the prompt.
                            memoryText = retrieved.status() == MemoryRetrieval.Status.NO_MATCH
                                    ? MemoryPromptRenderer.NOTHING_RELEVANT
                                    : MemoryPromptRenderer.render(
                                            book,
                                            owner,
                                            caller,
                                            config.memory.limits(),
                                            config.memory.compactAtPercent,
                                            gateways.redactor());
                        }
                        String continuity = continuity(owner, session, caller);
                        String social = InteractionStyle.appendTo(
                                config.companion.interactionStyle,
                                dev.friendai.features.social.BondPrompt.line(
                                        companion.bondTier(),
                                        companion.syncedMood(),
                                        companion.bondReasons(),
                                        companion.traits(),
                                        caller.access() == AccessLevel.OWNER && owner.equals(caller.uuid())));
                        return joinBlocks(memoryText, continuity, social);
                    }
                },
                toolCatalog);
        brain.setTradingTurnPort(session.tradingAuthority());
        // A public turn reads only what others heard; a private turn may also read the whispers it was part of.
        brain.setRecentConversationSource(new dev.friendai.agent.turn.RecentConversationSource() {
            @Override
            public List<Message> recent(Caller principal, int limit) {
                return recentConversation(owner, principal, limit, false);
            }

            @Override
            public List<Message> recent(Caller principal, int limit, Audience audience) {
                return recentConversation(owner, principal, limit, !audience.broadcast());
            }
        });
        // The planner grounds a follow-up in the same delivered lines and the same visible facts the reply prompt
        // uses, so "the second one" or "there" is resolved from evidence instead of guessed. A guest sees their own
        // lines and their own facts only; a trusted player never sees the owner's private block.
        session.dialogueEvidence((caller, playerText) -> {
            List<Message> rows =
                    recentConversation(owner, caller, dev.friendai.agent.turn.RecentConversationSource.BUDGET_MESSAGES);
            // The line being planned is already the order itself; leaving its own echo in the dialogue would let a
            // reference "resolve" from the sentence that makes it, so the current line is never evidence.
            if (!rows.isEmpty()
                    && playerText != null
                    && !playerText.isBlank()
                    && rows.get(rows.size() - 1).role() == Role.USER
                    && playerText
                            .strip()
                            .equals(rows.get(rows.size() - 1).text().strip())) {
                rows = rows.subList(0, rows.size() - 1);
            }
            List<String> spoken = new ArrayList<>();
            for (Message message : rows) {
                String prefix = message.role() == Role.USER
                        ? (caller == null || owner.equals(caller.uuid()) ? "Owner: " : "Player: ")
                        : "Companion: ";
                spoken.add(prefix + message.text());
            }
            String remembered = "";
            boolean memoryGrounds = false;
            if (config.memory.enabled) {
                MemoryBook book = memory.book(owner);
                MemoryRetrieval.Result retrieved = MemoryRetrieval.lookup(
                        book,
                        owner,
                        caller,
                        playerText,
                        config.memory.retrievalSettings(),
                        retrievalCache,
                        gateways.redactor());
                // Only a retrieval hit says memory speaks to this line. The render fallback below keeps the prompt
                // whole, but a merely nonempty block (a language fact, say) grounds no reference.
                memoryGrounds = retrieved.selected();
                remembered = retrieved.text();
                if (remembered.isEmpty() && retrieved.status() != MemoryRetrieval.Status.NO_MATCH) {
                    remembered = MemoryPromptRenderer.render(
                            book,
                            owner,
                            caller,
                            config.memory.limits(),
                            config.memory.compactAtPercent,
                            gateways.redactor());
                }
                if (MemoryPromptRenderer.NOTHING_REMEMBERED.equals(remembered)) remembered = "";
            }
            return CompanionSession.Dialogue.of(spoken, remembered, memoryGrounds);
        });
        brain.setTradingPromptSource((caller, request) -> {
            if (caller.access() != AccessLevel.OWNER
                    || !owner.equals(caller.uuid())
                    || !(companion.level() instanceof ServerLevel level)) return "";
            var book = trading.book(owner);
            var tradingConfig = settings.get().trading();
            return TradePromptSummary.render(
                    book,
                    companion.hands().player().getUUID(),
                    request,
                    level.getServer().overworld().getGameTime(),
                    tradingConfig.quoteFreshTicks(),
                    tradingConfig.locationFreshTicks());
        });
        brain.setSkillSource((caller, message, turn) -> skills.begin(
                owner,
                caller,
                message,
                turn,
                companion.executionCoordinator().currentToolName(),
                brain.isSkillFreeTimeTurn(),
                false,
                companion.combatController().state()
                        != dev.friendai.features.combat.minecraft.CombatController.State.IDLE));
        brain.setObserver(BrainObservers.of(
                debugObserver,
                new dev.friendai.agent.turn.BrainObserver() {
                    @Override
                    public void onReply(Caller caller, String text, Audience audience) {
                        dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                                .ifPresent(runtime -> runtime.socialDirector()
                                        .companionSpoke(
                                                owner,
                                                runtime.server().overworld().getGameTime()));
                    }
                },
                new TranscriptObserver(
                        transcripts.book(owner),
                        owner,
                        System::currentTimeMillis,
                        gateways.redactor(),
                        uuid -> memory.book(owner)
                                .player(uuid)
                                .map(PlayerRecord::lastName)
                                .orElse(""))));
        brain.setPlannerPort(plannersFacade.portFor(owner, companion, session));
        brain.setDialogueGateway(() -> gateways.dialogue(session));
        brain.setEventsGateway(() -> gateways.events(session));
        brain.setAgentSettings(() -> new dev.friendai.agent.turn.AgentSettings(
                config.agent.toolRouting,
                dev.friendai.agent.turn.AgentSettings.Autonomy.parse(config.agent.autonomy),
                config.agent.maxReplans,
                config.agent.goalTickSec,
                config.agent.promptBudget,
                config.agent.plannerTimeoutSec,
                PlannerMode.parse(config.agent.plannerMode),
                config.agent.recoveryFailureLimit,
                config.agent.recoveryCooldownSec));
        brain.setPlaceSource(caller -> config.places.enabled ? placeService.promptBlock(companion, caller) : "");
        brain.setPlacedSource(caller -> config.places.enabled ? placedService.promptBlock(companion, caller) : "");
        brain.setGoalSource(caller -> {
            var board = goals.board(owner);
            goalOutcomes.captureCheckability(owner, board);
            var primary = board.primary();
            String plan = "";
            List<String> tools = List.of();
            boolean planQueued = false;
            if (primary.isPresent() && primary.get().planId() != 0) {
                long planId = primary.get().planId();
                var queued = companion.executionCoordinator().queue().plan(planId);
                plan = queued.isPresent()
                        ? "plan #" + planId + " "
                                + companion
                                        .executionCoordinator()
                                        .queue()
                                        .planStatus(planId)
                                        .name()
                                        .toLowerCase(java.util.Locale.ROOT)
                                        .replace('_', ' ')
                        : "plan #" + planId + " is no longer queued";
                tools = queued.map(CompanionSessions::toolsOf).orElse(List.of());
                planQueued = queued.isPresent()
                        && !companion
                                .executionCoordinator()
                                .queue()
                                .jobsOfPlan(planId)
                                .isEmpty();
            }
            var facts = new dev.friendai.task.queue.CompanionGuardFacts(companion);
            facts.refresh();
            return board.view(plan, facts, tools, companion.level().getGameTime(), planQueued);
        });
        SessionEvents agent = new SessionEvents(
                owner,
                companion,
                session,
                goals,
                goalOutcomes,
                debug,
                (goalId, success, text) -> skillOutcome(
                        owner,
                        "goal:" + goalId,
                        success
                                ? dev.friendai.foundation.teaching.TeachingContext.OutcomeKind.GOAL_SUCCESS
                                : dev.friendai.foundation.teaching.TeachingContext.OutcomeKind.GOAL_FAILURE,
                        text));
        companion.executionCoordinator().setStructureBuilder(new ConstructionStructureBuilder());
        // The building switch is enforced where a step starts, from the registry's own classification of the tool.
        companion.executionCoordinator().setBuildTools(taskTools);
        // A retry continues what its failed attempt committed, through the same decoders a reload uses.
        TaskRestoreRegistry retryRegistry = taskRestoreRegistry();
        companion.executionCoordinator().setRetryRestore(retryRegistry.retryRestorer());
        companion.executionCoordinator().setCommitsWorldEffects(retryRegistry::commitsWorldEffects);
        // A crash summary can reach a prompt or the owner, so it is masked with the same configured secrets.
        companion.executionCoordinator().setRedactor(gateways.redactor());
        companion.executionCoordinator().setRepairFactory((principal, args) -> {
            var definition = taskTools.get("obtain_item");
            if (definition == null) return Optional.empty();
            // Plan repair consent is permission to try a remedy inside the requester's own authority, never a way to
            // borrow the companion's: the registered definition's minimum access is checked against the requester's
            // live trust when the remedy is admitted and again when it activates, so a guest or a revoked trusted
            // player starts no gathering work.
            return Optional.of(new RepairPlan(
                    TaskToolRuntime.principalStepFactory(definition, principal, args), definition.creativeSensitive()));
        });
        companion.executionCoordinator().setEventSink(new TaskEventSink() {
            @Override
            public void onFinished(int id, String toolName, TaskStatus status, String summary) {
                onFinished(id, 0, toolName, status, summary);
            }

            @Override
            public void onFinished(int id, long planId, String toolName, TaskStatus status, String summary) {
                onFinished(id, planId, toolName, status, summary, Optional.empty());
            }

            @Override
            public void onFinished(
                    int id,
                    long planId,
                    String toolName,
                    TaskStatus status,
                    String summary,
                    Optional<TaskWorkResult> workResult) {
                onFinished(
                        id,
                        planId,
                        toolName,
                        status == TaskStatus.SUCCESS ? TaskDisposition.SUCCESS : TaskDisposition.FAILED,
                        summary,
                        workResult,
                        0);
            }

            @Override
            public void onFinished(
                    int id,
                    long planId,
                    String toolName,
                    TaskDisposition disposition,
                    String summary,
                    Optional<TaskWorkResult> workResult,
                    long execution) {
                if (!isCurrent(session, companion)) return;
                // The structured lifecycle producer owns task.finish; this callback keeps history and speech only.
                debug.historyOf(owner).add(new TaskRecord(id, toolName, disposition, summary));
                boolean ok = disposition == TaskDisposition.SUCCESS;
                if (ok && companion.owner().isPresent()) {
                    // A direct job that succeeded while the owner was there is shared work; a free-time shift is a
                    // plan.
                    companion.noteSharedWork();
                }
                long goalId = planId == 0
                        ? 0
                        : goals.board(owner).all().stream()
                                .filter(goal -> goal.planId() == planId)
                                .mapToLong(dev.friendai.agent.goal.Goal::id)
                                .findFirst()
                                .orElse(0);
                String extra = agent.extra(disposition, execution, planId, toolName, summary, workResult);
                var local = session.settleLocalTask(id);
                if (local != null) {
                    reportLocalOutcome(session, speaker, local, toolName, disposition, summary);
                    return;
                }
                postFromSession(
                        session,
                        companion,
                        owner,
                        new BrainEvent.TaskFinished(
                                id, planId, goalId, toolName, disposition, summary, extra, workResult));
            }

            @Override
            public void onCancelled(int id, String toolName, String reason) {
                onCancelled(id, 0, toolName, reason);
            }

            @Override
            public void onCancelled(int id, long execution, String toolName, String reason) {
                if (!isCurrent(session, companion)) return;
                // The structured lifecycle producer owns task.cancel; this callback keeps history and speech only.
                agent.cancelled(execution);
                debug.historyOf(owner).add(new TaskRecord(id, toolName, TaskDisposition.CANCELLED, reason));
                var local = session.settleLocalTask(id);
                if (local != null) {
                    reportLocalOutcome(session, speaker, local, toolName, TaskDisposition.CANCELLED, reason);
                    return;
                }
                postFromSession(session, companion, owner, new BrainEvent.TaskCancelled(id, toolName, reason));
            }

            @Override
            public void onJobFinished(long jobId, long planId, String toolName, TaskStatus status, String summary) {
                onJobFinished(
                        jobId,
                        planId,
                        toolName,
                        status == TaskStatus.SUCCESS ? TaskDisposition.SUCCESS : TaskDisposition.FAILED,
                        summary,
                        0);
            }

            @Override
            public void onJobFinished(
                    long jobId,
                    long planId,
                    String toolName,
                    TaskDisposition disposition,
                    String summary,
                    long execution) {
                onJobFinished(jobId, planId, toolName, disposition, summary, execution, Optional.empty());
            }

            @Override
            public void onJobFinished(
                    long jobId,
                    long planId,
                    String toolName,
                    TaskDisposition disposition,
                    String summary,
                    long execution,
                    Optional<TaskWorkResult> workResult) {
                if (!isCurrent(session, companion)) return;
                if (planId != 0) { // direct jobs are recorded through onFinished/onCancelled
                    debug.historyOf(owner).add(new TaskRecord((int) jobId, toolName, disposition, summary, workResult));
                    agent.jobSettled(disposition, execution, planId, jobId, toolName, workResult);
                }
            }

            @Override
            public void onPlanFinished(long planId, String goal, boolean success, String summary) {
                onPlanFinished(planId, goal, success ? TaskDisposition.SUCCESS : TaskDisposition.FAILED, summary);
            }

            @Override
            public void onPlanFinished(long planId, String goal, TaskDisposition disposition, String summary) {
                onPlanFinished(planId, goal, disposition, summary, Optional.empty());
            }

            @Override
            public void onPlanFinished(
                    long planId,
                    String goal,
                    TaskDisposition disposition,
                    String summary,
                    Optional<TaskWorkResult> workResult) {
                if (!isCurrent(session, companion)) return;
                // A settled plan starts fresh if its id is ever reused, and its budget entry stops growing.
                session.planReplans().settled(planId);
                if (session.replacedPlans().remove(planId)
                        || freeTime.onPlanEnded(owner, companion, planId, disposition, summary)) {
                    return;
                }
                // Facts and the replan charge are read while the goal still owns the plan; the plan's end then frees
                // the goal before the model's recovery turn can ask to link the next one.
                String extra = agent.extra(disposition, 0, planId, goal, summary, workResult);
                releaseEndedPlan(owner, planId);
                retainReferencedGoals(companion);
                postFromSession(
                        session,
                        companion,
                        owner,
                        new BrainEvent.PlanFinished(planId, goal, disposition, summary, extra, workResult));
            }

            @Override
            public void onPlanBlocked(
                    long planId,
                    String goal,
                    long jobId,
                    String toolName,
                    String reason,
                    int remaining,
                    boolean remainingExact) {
                onPlanBlocked(
                        planId, goal, jobId, toolName, reason, remaining, remainingExact, Optional.empty(), false);
            }

            @Override
            public void onPlanBlocked(
                    long planId,
                    String goal,
                    long jobId,
                    String toolName,
                    String reason,
                    int remaining,
                    boolean remainingExact,
                    Optional<TaskWorkResult> workResult,
                    boolean reportOnly) {
                if (!isCurrent(session, companion)) return;
                // The blocked plan may have stopped holding a finished goal; keep only what the queue still names.
                retainReferencedGoals(companion);
                emitTask(dev.friendai.execution.log.TaskLogEvents.queueBlock(
                        owner, companion.getUUID(), logSession, planId, jobId, toolName, reason, remaining));
                if (session.replacedPlans().contains(planId)
                        || freeTime.onPlanEnded(owner, companion, planId, false, reason)) {
                    return;
                }
                var blocked = new BrainEvent.PlanBlocked(
                        planId,
                        goal,
                        jobId,
                        toolName,
                        reason,
                        remaining,
                        remainingExact,
                        reportOnly ? "" : agent.extra(false, planId, toolName, reason, workResult),
                        workResult,
                        reportOnly);
                if (reportOnly) post(owner, blocked);
                else postFromSession(session, companion, owner, blocked);
            }

            @Override
            public void onPlanDecisionReminder(
                    long planId,
                    long jobId,
                    String goal,
                    String reason,
                    java.util.function.BooleanSupplier stillWaiting) {
                postFromSession(
                        session,
                        companion,
                        owner,
                        new BrainEvent.BlockerNotice(
                                "[event] plan #" + planId + " (" + goal + ") still needs a decision at job #" + jobId
                                        + ": " + reason,
                                reason,
                                () -> isCurrent(session, companion)
                                        && companion.owner().isPresent()
                                        && stillWaiting.getAsBoolean()));
            }

            @Override
            public void onNotice(String text) {
                postFromSession(session, companion, owner, new BrainEvent.WorldNotice(text));
            }

            @Override
            public void onRecoveryNotice(String text) {
                postFromSession(session, companion, owner, new BrainEvent.WorldNotice(text, true));
            }

            @Override
            public void onRoutineNotice(String text) {
                if (isCurrent(session, companion)) post(owner, new BrainEvent.RoutineNotice(text));
            }

            @Override
            public void onPlace(PlaceCandidate candidate, String toolName) {
                if (!isCurrent(session, companion)) return;
                // Not news for the model: a successful task quietly refreshes the owner's place book.
                placeService.autoRegister(companion, candidate);
            }

            @Override
            public void onDiagnostic(dev.friendai.execution.log.TaskLogEvent event) {
                if (!isCurrent(session, companion) || event == null) return;
                if (dev.friendai.foundation.diagnostics.LogEvents.TASK_START.equals(event.event()))
                    agent.started(event.context().execution());
                if (dev.friendai.foundation.diagnostics.LogEvents.TASK_CANCEL.equals(event.event())
                        || dev.friendai.foundation.diagnostics.LogEvents.TASK_FINISH.equals(event.event())
                                && "start_failed".equals(event.facts().get("reason")))
                    agent.cancelled(event.context().execution());
                dev.friendai.execution.log.TaskLogCorrelation correlation = debug.correlation(owner);
                long parent = correlation.parentSeq(event);
                java.util.Map<String, String> data = new java.util.LinkedHashMap<>(
                        dev.friendai.foundation.diagnostics.LogEventData.build(event.context(), event.facts()));
                long cause = parent;
                if (parent < 0L) {
                    cause = 0L;
                    data.put("unresolved", event.parent().name().toLowerCase(java.util.Locale.ROOT));
                }
                long seq = debug.pipeline()
                        .emit(new dev.friendai.foundation.diagnostics.LogRecord(
                                0L,
                                0L,
                                dev.friendai.foundation.diagnostics.LogLevel.INFO,
                                dev.friendai.foundation.diagnostics.LogCategory.TASK,
                                dev.friendai.foundation.diagnostics.LogKind.TASK,
                                event.event(),
                                owner,
                                companion.getUUID(),
                                logSession,
                                event.context().turn(),
                                event.context().plan(),
                                event.context().job(),
                                event.context().task(),
                                event.tool(),
                                cause,
                                event.durationMs(),
                                event.tool() + ": " + event.status(),
                                data,
                                null));
                if (event.starts()) {
                    correlation.recordStart(event, seq);
                } else if (event.terminal()) {
                    correlation.recordTerminal(event);
                }
            }

            @Override
            public void onDebug(String text) {
                if (!isCurrent(session, companion)) return;
                // The pipeline already projects this record into the owner's ring and the file, so the menu and the
                // JSONL each receive it once; appending the raw text here as well would show every line twice.
                emitTask(dev.friendai.execution.log.TaskLogEvents.progress(
                        owner, companion.getUUID(), logSession, 0L, text));
            }
        });
        session.attach(companion, brain);
        // A queue restored from disk may hold a guard naming a goal that settled before the last save; the record is
        // kept before anything runs, so a reload never turns a settled goal into an unknown one.
        retainReferencedGoals(companion);
        FriendaiMod.LOGGER.debug("Created brain for {}", owner);
        return session;
    }

    private void postFromSession(CompanionSession session, CompanionEntity companion, UUID owner, BrainEvent event) {
        if (!isCurrent(session, companion)) return;
        // A work report gets a turn of its own: the social director holds its openings back for a moment, so the
        // report is not batched with small talk and the companion can still act on it.
        dev.friendai.server.runtime.ServerRuntimeRegistry.find(server)
                .ifPresent(runtime -> runtime.socialDirector()
                        .workReported(owner, runtime.server().overworld().getGameTime()));
        post(owner, event);
    }

    private void emitTask(dev.friendai.foundation.diagnostics.LogRecord record) {
        debug.pipeline().emit(record);
    }

    private boolean isCurrent(CompanionSession session, CompanionEntity companion) {
        return sessions.get(session.owner()) == session && session.companion() == companion;
    }

    /** The single runtime authority ledger for this owner; tasks must reuse it and never rebuild scopes. */
    public TradeAuthority tradeAuthorityFor(UUID owner) {
        if (owner == null) throw new IllegalArgumentException("trade authority owner is required");
        return session(owner).tradingAuthority().authority();
    }

    /** Revokes every runtime trading scope when server trading is disabled. */
    public void invalidateTradingAuthorities(String reason) {
        sessions.snapshot().forEach(session -> session.tradingAuthority().invalidateAll(reason));
    }
}
