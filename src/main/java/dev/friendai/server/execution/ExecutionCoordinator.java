package dev.friendai.server.execution;

import com.google.gson.JsonObject;
import dev.friendai.agent.verify.LoopMetrics;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.log.ExecutionTiming;
import dev.friendai.execution.log.TaskLogEvent;
import dev.friendai.execution.log.TaskLogEvents;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.GuardFacts;
import dev.friendai.execution.queue.HoldKey;
import dev.friendai.execution.queue.IdleRepairPolicy;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanInterpreter;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.PlanRecord;
import dev.friendai.execution.queue.PlanRepair;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.queue.QueueHold;
import dev.friendai.execution.queue.QueuePolicy;
import dev.friendai.execution.queue.QueueSave;
import dev.friendai.execution.queue.QueueText;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.queue.RetryPolicy;
import dev.friendai.execution.queue.RetryResume;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.acquisition.minecraft.tool.ObtainTools;
import dev.friendai.features.creative.CreativeAction;
import dev.friendai.features.creative.CreativeActionContext;
import dev.friendai.features.navigation.minecraft.task.FollowTask;
import dev.friendai.features.places.PlaceCandidate;
import dev.friendai.features.survival.minecraft.task.RecoverDropsTask;
import dev.friendai.foundation.diagnostics.ClockGapPolicy;
import dev.friendai.foundation.diagnostics.DiagnosticClock;
import dev.friendai.foundation.diagnostics.IntegratedPauseWatch;
import dev.friendai.foundation.diagnostics.LogContext;
import dev.friendai.foundation.movement.MovementOrders;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.server.creative.CreativeModeService;
import dev.friendai.server.execution.ActiveTaskController.ActiveTask;
import dev.friendai.server.execution.tools.CheckpointRestorer;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskExecutionPort;
import dev.friendai.task.TaskState;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.task.plan.PlanEntry;
import dev.friendai.task.plan.PlanStepFactory;
import dev.friendai.task.plan.SequenceTask;
import dev.friendai.task.plan.StepFactory;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Runs one task at a time and schedules durable jobs when no urgent or direct task owns the coordinator. */
public final class ExecutionCoordinator implements TaskExecutionPort {
    private static final int POLL_INTERVAL_TICKS = 10;
    /** The one reason running, frozen and restored work gives when the grant behind it was withdrawn. */
    static final String REVOKED = "the grant behind this work was revoked";

    /**
     * Who asked for a direct activation, recorded as the {@code task.start} origin: the owner's command or the brain's
     * tool call, the companion's own decision, the owner's menu, or a restored activation after a reload.
     */
    public static final String ORIGIN_COMMAND = "command";

    public static final String ORIGIN_AUTONOMY = "autonomy";
    public static final String ORIGIN_MENU = "menu";
    static final String ORIGIN_RESTORE = "restore";

    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/task");
    private final CompanionEntity companion;
    private final IntSupplier timeoutSec;
    private final BooleanSupplier defaultFollow;
    private final Supplier<ServerSettings> settingsSupplier;
    private final ActiveTaskController activeTasks;
    private final QueueDriver queueDriver;
    /** Cancel, skip and clear: every operation that mutates the queue from outside the tick. */
    private final QueueMutationService mutations;
    /** What this companion's loop decided in the current window; written to the debug log and then reset. */
    private final RunnerMetricsView metrics = new RunnerMetricsView();
    /** Whether the idle fallback may walk to the owner; free time narrows it (see DefaultActivityPolicy). */
    private final BooleanSupplier mayFollowOwner;
    /** A movement order is a task without a job behind it, so waiting in place never pins the queue. */
    private static boolean movementOrder(ActiveTask active) {
        return active != null && active.jobId() == 0 && MovementOrders.isOrder(active.toolName());
    }

    private final TaskEventDispatcher events = new TaskEventDispatcher();

    private RepairSteps repairFactory;
    /** Rebuilds a task from the checkpoint its failed attempt saved, so a retry continues instead of repeating. */
    private CheckpointRestorer retryRestore;
    /** Whether a tool commits world effects before it finishes; the retry policy asks this about a crashed attempt. */
    private Predicate<String> commitsWorldEffects = tool -> false;
    /** Progress left by failed attempts, keyed by job and checked against its arguments at the next activation. */
    private final RetryCheckpoints retryCheckpoints = new RetryCheckpoints();
    /** The catalog group of every task tool, so the building switch knows which steps it withholds. */
    private Map<String, dev.friendai.agent.tools.ToolGroup> buildToolGroups = Map.of();
    /** Every tool that declared itself as building when it registered, whatever its catalog group. */
    private java.util.Set<String> markedBuildingTools = java.util.Set.of();

    private dev.friendai.task.structure.StructureBuilder structureBuilder =
            new dev.friendai.features.construction.minecraft.build.ConstructionStructureBuilder();

    private record RepairRequest(long jobId, String item, boolean stock) {}

    private final java.util.Set<RepairRequest> repairRequests = new java.util.HashSet<>();
    /**
     * Each live automatic remedy and whether its hold was mirrored from the blocked step. The remedy-to-step link
     * itself is derived from the queue through {@link dev.friendai.execution.queue.AutomaticRepairs}, so a restored
     * queue keeps it without a second saved structure.
     */
    private final java.util.LinkedHashMap<Long, Boolean> repairs = new java.util.LinkedHashMap<>();

    /** Enough for every job a default queue can hold; beyond that the oldest entry is dropped, not the work. */
    private static final int MAX_TRACKED_REPAIRS = 64;

    private static final dev.friendai.execution.queue.ToolRepairRule REPAIR_TOOLS =
            dev.friendai.execution.queue.ToolRepairRule.vanillaPickaxes();
    private int idleRepairAttempts;
    private int idleRepairInserted;

    /** The last direct job the companion started, kept so the owner can retry it once it stopped or failed. */
    private Started lastStarted;

    /** How that job ended, so a Retry click names a job whose outcome is known instead of replaying whatever is last. */
    private RetryPolicy.Last lastDirect;

    /** The tool invocation the runner is executing right now; runner-local, never read by a worker. */
    private LogContext invocationContext = LogContext.NONE;

    /** How often the material reserve is recomposed while nothing transitions; one second of game time. */
    private static final long MATERIAL_RESERVE_INTERVAL = 20L;

    private long materialReserveTick = Long.MIN_VALUE;
    private int materialReserveTaskId = -1;

    private final DiagnosticClock diagnosticClock;
    private long lastTickWall = -1L;
    private boolean clockGapReported;
    /** Paused wall time accumulated at the previous tick, so a pause shows up as the interval it covered. */
    private long lastPausedMillis;
    /** How long the last completed runner tick itself took, so a gap can be attributed to work this tick really did. */
    private long lastTickWorkNanos;

    private record Started(long jobId, QueuedStep step, StepFactory factory, LogContext context) {}

    private boolean paused;
    private boolean suspended;
    /** The owner asked for a hold; a later join must not undo it. */
    private boolean manualPause;

    private boolean stoppedByOrder;

    /**
     * One restored activation the save carried and the runner has not started yet. It waits for the owner to come
     * back (or for the free-time policy to resume the runner), because the owner's pause must outlive the reload; a
     * save may carry several, and each belongs to its own job.
     */
    public record RestoredActivation(Task task, long jobId, int elapsedTicks, int timeoutSec) {}

    private final HoldRegistry holds = new HoldRegistry();

    public ExecutionCoordinator(CompanionEntity companion, IntSupplier timeoutSec, BooleanSupplier defaultFollow) {
        this(companion, timeoutSec, defaultFollow, () -> true, companion::serverSettings);
    }
    /** A runner that knows whether following is its business at all; the real entity passes the free-time gate. */
    public ExecutionCoordinator(
            CompanionEntity companion,
            IntSupplier timeoutSec,
            BooleanSupplier defaultFollow,
            BooleanSupplier mayFollowOwner) {
        this(companion, timeoutSec, defaultFollow, mayFollowOwner, companion::serverSettings);
    }

    public ExecutionCoordinator(
            CompanionEntity companion,
            IntSupplier timeoutSec,
            BooleanSupplier defaultFollow,
            BooleanSupplier mayFollowOwner,
            Supplier<ServerSettings> settingsSupplier) {
        this(companion, timeoutSec, defaultFollow, mayFollowOwner, settingsSupplier, DiagnosticClock.system());
    }

    ExecutionCoordinator(
            CompanionEntity companion,
            IntSupplier timeoutSec,
            BooleanSupplier defaultFollow,
            BooleanSupplier mayFollowOwner,
            Supplier<ServerSettings> settingsSupplier,
            DiagnosticClock clock) {
        this.companion = companion;
        this.timeoutSec = timeoutSec;
        this.defaultFollow = defaultFollow;
        this.mayFollowOwner = mayFollowOwner;
        this.settingsSupplier = settingsSupplier;
        this.diagnosticClock = clock;
        this.activeTasks = new ActiveTaskController(timeoutSec, clock);
        this.activeTasks.setDiagnostics(event -> emit(sink -> sink.onDiagnostic(event)));
        this.queueDriver = new QueueDriver(this);
        this.mutations = new QueueMutationService(this);
    }

    public void applySettings(ServerSettings settings) {
        queueDriver.applySettings(settings);
    }

    private void syncSettings() {
        applySettings(settingsSupplier.get());
    }

    /** The queue owner, shared with the queue driver and the mutation service. */
    QueueDriver queueDriver() {
        return queueDriver;
    }

    RunnerMetricsView metrics() {
        return metrics;
    }

    ActiveTaskController activeTasks() {
        return activeTasks;
    }

    CompanionEntity companion() {
        return companion;
    }

    /** The task factory of the tool that can supply a missing fact, and the creative authority it declares. */
    public record RepairPlan(StepFactory factory, boolean creativeSensitive) {
        public RepairPlan {
            if (factory == null) throw new IllegalArgumentException("a repair needs a step factory");
        }
    }

    /**
     * How a pending job's unmet, repairable fact becomes a task: the admission gate and the task factory of the tool
     * that can supply it, scoped to the blocked job's requester. A runner without one starts no automatic repair.
     */
    @FunctionalInterface
    public interface RepairSteps {
        /** The task to insert, or empty when the requester may not use the repair tool at all. */
        Optional<RepairPlan> forCaller(java.util.UUID principal, JsonObject args);
    }

    public void setRepairFactory(RepairSteps factory) {
        this.repairFactory = factory;
    }

    /**
     * Supplies what the building switch needs from the tool registry: the catalog group of every task tool and the
     * names that declared themselves as building. The activation boundary can then recognise a building step without
     * asking a factory. A runner without one treats no tool as building, which is correct for every test that drives a
     * task directly.
     */
    public void setBuildTools(
            Map<String, dev.friendai.agent.tools.ToolGroup> groups, java.util.Set<String> markedBuilding) {
        this.buildToolGroups = groups == null ? Map.of() : Map.copyOf(groups);
        this.markedBuildingTools = markedBuilding == null ? Set.of() : Set.copyOf(markedBuilding);
    }

    /** The same declaration from a definition map, for a caller that has the definitions rather than a catalog. */
    public void setBuildTools(Map<String, dev.friendai.server.execution.tools.TaskToolDefinition> definitions) {
        Map<String, dev.friendai.agent.tools.ToolGroup> groups = new java.util.HashMap<>();
        java.util.Set<String> marked = new java.util.HashSet<>();
        definitions.forEach((name, definition) -> {
            groups.put(name, definition.catalogMeta().group());
            if (definition.queueTraits().builds()) marked.add(name);
        });
        setBuildTools(groups, marked);
    }

    /** The catalog group of every task tool; empty for a runner that registered none. */
    Map<String, dev.friendai.agent.tools.ToolGroup> buildToolGroups() {
        return buildToolGroups;
    }

    /** Every tool that declared itself as building when it registered. */
    Set<String> markedBuildingTools() {
        return markedBuildingTools;
    }

    /**
     * Supplies the decoders that rebuild a task from the checkpoint a failed attempt saved. A runner without one can
     * only restart a job, which is correct for every tool that commits nothing before it finishes.
     */
    public void setRetryRestore(CheckpointRestorer restorer) {
        this.retryRestore = restorer;
    }

    /** Tells the retry policy which tools may have changed the world before a crash stopped them. */
    public void setCommitsWorldEffects(Predicate<String> policy) {
        this.commitsWorldEffects = policy == null ? tool -> false : policy;
    }

    /** The progress kept for jobs that failed and may run again; the persistence layer saves and restores it. */
    public RetryCheckpoints retryCheckpoints() {
        return retryCheckpoints;
    }

    /**
     * Why a retry of this job must not restart it, or empty when the retry may continue. Only a committing tool that
     * left the deliberate "wait for the owner" marker is refused: it crashed, so repeating it could apply an effect the
     * world already saw. No entry at all means the attempt stopped cleanly without saving progress — it had not crossed
     * its commit boundary yet — and that request may run again from intent.
     */
    public Optional<String> retryBlockedReason(Job job) {
        if (job == null || !commitsWorldEffects.test(job.tool())) return Optional.empty();
        if (!retryCheckpoints.peek(job.id()).map(entry -> !entry.resumable()).orElse(false)) return Optional.empty();
        return Optional.of("the earlier " + job.tool()
                + " may already have changed the world before it could record what it did;"
                + " check what it did before asking for it again");
    }

    /**
     * Keeps a failed attempt's checkpoint for a job, so its next attempt resumes rather than repeats. The queue's own
     * retry and the owner's later {@code queue_edit retry} both read it, so it is kept whenever the attempt failed and
     * the job is still listed; a job that leaves the queue takes its entry with it ({@code retainOnly}), and a caller
     * that drops the job explicitly ({@link #retryLast}, a menu retry) carries it to the new one.
     */
    private void rememberRetry(ActiveTask active, boolean crashed) {
        String tool = active.toolName();
        Optional<TaskState> state = crashed ? Optional.empty() : persistenceState(active.task(), "task " + tool);
        JsonObject args = queueDriver.queue().job(active.jobId()).map(Job::args).orElse(null);
        if (args == null) {
            retryCheckpoints.drop(active.jobId());
            return;
        }
        if (RetryResume.decide(state.isPresent(), crashed, commitsWorldEffects.test(tool)) == RetryResume.Action.ASK) {
            // The attempt may already have changed the world without recording it: the next one waits for the owner.
            retryCheckpoints.keep(active.jobId(), fingerprint(args), null);
            return;
        }
        if (state.isEmpty()) {
            retryCheckpoints.drop(active.jobId());
            return;
        }
        retryCheckpoints.keep(active.jobId(), fingerprint(args), state.get());
    }

    /** The job arguments as saved progress sees them: an edit to them means the checkpoint describes another request. */
    private static String fingerprint(JsonObject args) {
        return args == null ? "" : args.toString();
    }

    /** Supplies special-structure construction through every task context this coordinator creates. */
    public void setStructureBuilder(dev.friendai.task.structure.StructureBuilder builder) {
        this.structureBuilder = builder == null ? dev.friendai.task.structure.StructureBuilder.NONE : builder;
    }

    public int idleRepairAttempts() {
        return idleRepairAttempts;
    }

    public int idleRepairInserted() {
        return idleRepairInserted;
    }

    public void setEventSink(TaskEventSink eventSink) {
        events.sink(eventSink);
    }

    /** Installs the redactor every crash summary uses; the owning session passes the gateway's configured secrets. */
    public void setRedactor(java.util.function.UnaryOperator<String> redactor) {
        activeTasks.setRedactor(redactor);
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    public boolean paused() {
        return paused || held();
    }

    /**
     * Whether the last thing that happened to the work was an explicit stop order ("stop, that's enough") and no new
     * work has been given since. An unfinished goal does not restart the work on its own while this holds: after
     * "stop" the goal nudge woke the planner a minute later and the companion went back to chopping.
     */
    public boolean stoppedByOrder() {
        return stoppedByOrder;
    }

    /** Called by the stop order itself, never by internal cancellations. */
    public void markStoppedByOrder() {
        stoppedByOrder = true;
    }

    public void suspend() {
        suspended = true;
        holdBody();
    }

    /**
     * Suspending stops the ticks, not the body: a vanilla path keeps ticking in the mob's own AI step, the move control
     * keeps its last wanted point and the walking inputs keep momentum, so a body already walking would finish that
     * step while nobody is watching it. Halt it where it stands and let the task pick up from there.
     */
    private void holdBody() {
        companion.withdrawMovement();
    }

    /**
     * The owner's own pause: the runner stops starting work and stays stopped through a rejoin or a respawn until it
     * is released. Resuming starts whatever was waiting.
     */
    public void setManualPause(boolean paused) {
        manualPause = paused;
        if (paused) {
            suspend();
            inTransition(events::flush);
        } else {
            resume();
        }
    }

    /** Whether the owner is holding the companion still. */
    public boolean manualPause() {
        return manualPause;
    }

    public void resume() {
        inTransition(() -> {
            suspended = manualPause;
            startPendingRestoredTask();
        });
    }

    private final java.util.List<RestoredActivation> pendingRestored = new java.util.ArrayList<>();

    /**
     * Drops every restored task that waits for the owner, so a stop or dismissal covers it too. None of them started,
     * so none has a slot of its own in the active or parked tasks and none owns a queue job yet.
     */
    public void discardPendingRestored() {
        pendingRestored.clear();
    }

    /**
     * Starts the restored activations the save carried once the runner may run: the owner is back and the owner's
     * pause — which may have come back with the save — is released. One takes the body; the rest stay queued here and
     * are started one at a time as the body frees, so every saved checkpoint keeps its own job and budget.
     */
    private void startPendingRestoredTask() {
        if (suspended) {
            return; // Kept for the next resume: a manual pause must not start what it was holding.
        }
        if (pendingRestored.isEmpty()) return;
        for (RestoredActivation activation : java.util.List.copyOf(pendingRestored)) {
            long jobId = activation.jobId();
            if (jobId == 0) {
                // A stand-alone task has no queue row of its own and waits for the owner, never for a job.
                if (companion.owner().isEmpty()) continue;
                pendingRestored.remove(activation);
                restore(activation.task(), activation.elapsedTicks(), activation.timeoutSec());
                continue;
            }
            Job job = queueDriver.queue().job(jobId).orElse(null);
            if (job == null || job.state() != JobState.RUNNING) {
                pendingRestored.remove(activation);
                continue;
            }
            if (activeTask() != null) return;
            pendingRestored.remove(activation);
            startRestoredTask(activation.task(), job, activation.elapsedTicks(), activation.timeoutSec());
        }
    }

    /** Whether a saved activation still waits here for the body or for its owner. */
    private boolean hasPendingRestored() {
        return !pendingRestored.isEmpty();
    }

    @Override
    public boolean suspended() {
        return suspended;
    }

    @Override
    public TaskExecutionPort.Hold acquireCombatHold() {
        return acquireHold(HoldReason.COMBAT);
    }

    @Override
    public TaskExecutionPort.Hold acquireSelfCareHold() {
        return acquireHold(HoldReason.SELF_CARE);
    }

    public ExecutionHold acquireHold(HoldReason reason) {
        boolean first = !holds.held();
        ExecutionHold hold = holds.acquire(reason);
        // The holder takes the body over; a path left running would keep walking under it. Only the first hold does
        // this, so a second holder does not cancel what the first one just authorized.
        if (first) companion.withdrawMovement();
        return hold;
    }

    public boolean held() {
        return holds.held();
    }

    /**
     * Why no work runs, as a stable token the menu translates: the owner's own pause first, then the owner being
     * away, the server-wide switch, and finally a temporary hold such as combat. Empty while work may run.
     */
    public String holdReason() {
        if (manualPause) return "manual_pause";
        if (companion.owner().isEmpty()) return "owner_away";
        if (paused) return "paused";
        HoldReason temporary = holds.first();
        return temporary == null ? "" : temporary.name().toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public void notice(String text) {
        events.notice(text);
    }

    public void recoveryNotice(String text) {
        events.recoveryNotice(text);
    }

    @Override
    public void routineNotice(String text) {
        events.routineNotice(text);
    }

    public void debug(String text) {
        events.emit(sink -> sink.onDebug(text));
    }

    public Optional<Task> current() {
        return activeTasks.current();
    }
    /** Current task context for adapters such as movement controllers that tick below the Task boundary. */
    public TaskContext activeTaskContext() {
        return context();
    }

    public boolean currentIsDefaultActivity() {
        return activeTask() != null && activeTask().defaultActivity();
    }

    public boolean currentCreativeActionAllowed(CreativeAction action) {
        return activeTask() != null
                && CreativeModeService.isActionAuthorized(
                        companion, activeTask().creativeActionContext(), action);
    }

    public int currentId() {
        return activeTask() == null ? 0 : activeTask().id();
    }

    public JobQueue queue() {
        syncSettings();
        return queueDriver.queue();
    }
    /** Marks a queue plan as free time's own, so its jobs act under the autonomous rules. */
    public void markAutonomousPlan(long planId) {
        queueDriver.markAutonomous(planId);
    }

    public void unmarkAutonomousPlan(long planId) {
        queueDriver.unmarkAutonomous(planId);
    }
    /** True while the running task is a job of a plan free time started. */
    public boolean autonomousActive() {
        return activeTask() != null
                && activeTask().planId() > 0
                && queueDriver.isAutonomous(activeTask().planId());
    }
    /** True while a queued job belongs to the owner rather than to a plan free time started. */
    public boolean ownerWorkQueued() {
        for (Job job : queueDriver.queue().jobs())
            if (!JobQueue.terminal(job) && !queueDriver.isAutonomous(job.planId())) return true;
        return false;
    }

    /**
     * Whether work that can start now is already here: the active task (unless it is only the idle follow), a job
     * already running, or a pending job whose guards, holds, dependencies and plan status let the queue select it.
     * A job that is merely waiting on the world, a retry or the owner's decision is dormant and holds nothing back,
     * so a new order (a due routine) is not suppressed by work that cannot run anyway.
     */
    public boolean readyWorkAhead() {
        if (activeTask() != null && !activeTask().defaultActivity()) return true;
        JobQueue queue = queueDriver.queue();
        if (queue.jobs().stream().anyMatch(job -> job.state() == JobState.RUNNING)) return true;
        return QueuePolicy.next(queue, facts()).isPresent();
    }

    /** The tool that started the running task, empty when nothing runs. */
    public String currentToolName() {
        return activeTask() == null ? "" : activeTask().toolName();
    }

    /**
     * Whether any parked activation may take the body back now: its job is still queued and RUNNING and the owner is
     * not holding it. When none may, unrelated ready work is dispatched instead.
     */
    private boolean anyParkedMayRun() {
        JobQueue queue = queueDriver.queue();
        for (ActiveTaskController.Parked entry : activeTasks.allParked()) {
            Job job = queue.job(entry.task().jobId()).orElse(null);
            if (job != null && job.state() == JobState.RUNNING && !QueuePolicy.held(queue, job, facts())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the owner's local hold currently stops this activation's queued job, read through the same policy the
     * scheduler uses. Cheap when no hold exists: the map is usually empty.
     */
    private boolean heldByOwner(ActiveTask task) {
        if (task == null || task.jobId() <= 0) return false;
        JobQueue queue = queueDriver.queue();
        if (!queue.hasHolds()) return false;
        Job job = queue.job(task.jobId()).orElse(null);
        return job != null && QueuePolicy.held(queue, job, facts());
    }

    /** Whether this job is the action currently changing the world, so a pause on it needs an explicit boundary. */
    public boolean runningJobIs(long jobId) {
        ActiveTask active = activeTask();
        return active != null && active.jobId() == jobId && jobId > 0;
    }

    /** Whether any action of this plan is running right now. */
    public boolean runningJobIsInPlan(long planId) {
        ActiveTask active = activeTask();
        return active != null && active.planId() == planId && planId > 0;
    }
    /** Active queue intent, including its durable plan goal when this task belongs to a plan. */
    public Optional<String> currentQueueIntent() {
        if (activeTask() == null || activeTask().jobId() <= 0) return Optional.empty();
        Job job = queueDriver.queue().job(activeTask().jobId()).orElse(null);
        if (job == null) return Optional.empty();
        String goal = job.planId() <= 0
                ? ""
                : queueDriver.queue().plan(job.planId()).map(p -> p.goal()).orElse("");
        return Optional.of(
                goal.isBlank()
                        ? "queue job #" + job.id() + " " + job.tool()
                        : "queue plan " + goal + " (" + job.tool() + ")");
    }

    /**
     * The action the running job's own plan would start next if the job succeeded, or empty when nothing follows
     * it. A structured plan is walked from its committed cursor against the current facts; a flat plan uses the
     * dependency it declared ({@code after}). The queue, the cursor and its facts are only read: evaluating control
     * flow here never advances the plan. A task can use this to tell whether the plan behind it needs its result,
     * which is the existing dependency path and not a second one.
     */
    public Optional<QueuedStep> followingPlannedAction() {
        ActiveTask active = activeTask();
        if (active == null || active.jobId() <= 0 || active.planId() <= 0) return Optional.empty();
        PlanRecord plan = queueDriver.queue().plan(active.planId()).orElse(null);
        if (plan == null) return Optional.empty();
        if (plan.definition() != null && plan.cursor() != null) {
            PlanInterpreter.Transition transition = PlanInterpreter.advance(
                    plan.definition(), plan.cursor(), planFacts(plan), new PlanInterpreter.ActionResult.Succeeded());
            return transition.event() instanceof PlanInterpreter.Event.EmitAction emit
                    ? Optional.of(emit.step())
                    : Optional.empty();
        }
        return queueDriver.queue().jobsOfPlan(active.planId()).stream()
                .filter(job -> !JobQueue.terminal(job) && job.after().contains(active.jobId()))
                .min(java.util.Comparator.comparingLong(Job::order))
                .map(QueueDriver::step);
    }

    /**
     * True while a task that is neither the default activity, free time's nor a movement order runs: owner work comes
     * first. A movement order ("wait here", "come here") says where to be, not what to do, so free time keeps its
     * shift instead of reading it as work in the way.
     */
    public boolean busyWithOther() {
        return activeTask() != null
                && !activeTask().defaultActivity()
                && !autonomousActive()
                && !movementOrder(activeTask());
    }
    /** True while the runner is only holding a movement order, which queued work may end. */
    public boolean movementOrderActive() {
        return movementOrder(activeTask());
    }

    public Optional<Job> activeJob() {
        return queueDriver.queue().active();
    }

    public int pendingJobs() {
        return (int) queueDriver.queue().jobs().stream()
                .filter(j -> j.state() == JobState.PENDING)
                .count();
    }

    public boolean hasWork() {
        return queueDriver.queue().jobCount() > 0
                || (activeTask() != null && !activeTask().defaultActivity());
    }

    /** Work that a casual wait should leave alone, including plans that are between actions. */
    public boolean hasActiveWork() {
        ActiveTask active = activeTask();
        if (active != null
                && !active.defaultActivity()
                && (active.jobId() > 0 || !(active.task() instanceof FollowTask))) {
            return true;
        }
        JobQueue queue = queueDriver.queue();
        return queue.active().isPresent()
                || (queue.planCount() > 0 && QueuePolicy.statuses(queue).containsValue(PlanStatus.ACTIVE));
    }

    /** This companion's loop counters; the debug log writes {@link LoopMetrics#summary()} every twenty minutes. */
    public LoopMetrics loopMetrics() {
        return metrics.metrics();
    }

    public java.util.List<dev.friendai.presentation.companion.QueueRow> queueRows() {
        return queueDriver.queue().jobCount() == 0
                        && queueDriver.queue().plans().stream().noneMatch(p -> p.cursor() != null)
                ? java.util.List.of()
                : dev.friendai.presentation.companion.QueueRows.build(
                        queueDriver.queue(),
                        facts(),
                        activeTask() == null ? null : activeTask().task().describe());
    }

    public String queueSummary() {
        return queueDriver.queue().jobCount() == 0
                        && queueDriver.queue().plans().stream().noneMatch(p -> p.cursor() != null)
                ? current().map(Task::describe).orElse("none")
                : QueueText.summary(
                        queueDriver.queue(),
                        facts(),
                        activeTask() == null ? null : activeTask().task().describe());
    }

    /** Publishes a decision the running task already made; see {@link TaskContext#decision}. */
    public void decision(String event, String reason, java.util.Map<String, String> facts) {
        inTransition(() -> activeTasks.reportDecision(event, reason, facts));
    }

    /** Opens a nested span on the running activation; see {@link TaskContext#beginSpan}. */
    public dev.friendai.execution.log.TaskLogSpan beginSpan(
            LogContext parent, String operation, String reason, java.util.Map<String, String> facts) {
        return activeTasks.beginSpan(parent, operation, reason, facts);
    }

    /** Forwards a task's phase report to the running activation; see {@link TaskContext#progress}. */
    public void progress(dev.friendai.task.TaskPhase phase, int percent, String reason, String detail, long stamp) {
        inTransition(() -> activeTasks.reportPhase(phase, percent, reason, detail, stamp));
    }

    /** The answer to the owner's Retry, with the tool it concerns so a refusal can name it. */
    public record RetryAnswer(RetryPolicy.Outcome outcome, String tool) {
        public RetryAnswer {
            tool = tool == null ? "" : tool;
        }

        public boolean queued() {
            return outcome == RetryPolicy.Outcome.QUEUED;
        }
    }

    /**
     * Queues the last direct job again, unchanged, when {@code jobId} names it and it ended without doing the work.
     * A targeted request carries the id and the status the owner saw, so an older click cannot replay a newer job and
     * a job that succeeded meanwhile is not repeated. The older untargeted form applies the same rules to the
     * remembered job.
     *
     * @return the outcome; only {@link RetryPolicy.Outcome#QUEUED} queued a job
     */
    public RetryAnswer retryLast(long jobId, String expectedOutcome) {
        RetryPolicy.Last last = lastDirect;
        String tool = last == null ? "" : last.tool();
        boolean stillQueued = last != null
                && queueDriver
                        .queue()
                        .job(last.jobId())
                        .filter(job -> !JobQueue.terminal(job))
                        .isPresent();
        // The idle fallback (follow/stay) does not block a retry: enqueueing it replaces that task anyway.
        boolean busy = activeTask() != null && !activeTask().defaultActivity() && !movementOrder(activeTask());
        RetryPolicy.Outcome outcome = RetryPolicy.decide(
                Optional.ofNullable(last), new RetryPolicy.Request(jobId, expectedOutcome), stillQueued, busy);
        if (outcome != RetryPolicy.Outcome.QUEUED) return new RetryAnswer(outcome, tool);
        Started started = lastStarted;
        if (started == null || started.jobId() != last.jobId()) {
            // The job is remembered but its step is not, so there is nothing to replay from this session.
            return new RetryAnswer(RetryPolicy.Outcome.NOTHING, tool);
        }
        Optional<RetryCheckpoints.Entry> progress = retryCheckpoints.peek(last.jobId());
        if (progress.isPresent() && !progress.get().resumable()) {
            // The attempt may have committed an effect before it crashed and saved no position to continue from.
            // Restarting would apply that effect a second time, so the owner has to look before asking again.
            return new RetryAnswer(RetryPolicy.Outcome.UNRECORDED, tool);
        }
        // The progress must belong to the new job before it can start, because enqueue may launch it synchronously.
        long[] newJobId = {0L};
        enqueue(started.step(), started.factory, id -> {
            newJobId[0] = id;
            retryCheckpoints.carry(last.jobId(), id, fingerprint(started.step().args()));
        });
        queueDriver.queue().stampProvenance(newJobId[0], started.context());
        return new RetryAnswer(RetryPolicy.Outcome.QUEUED, tool);
    }

    /** {@code true} when the last direct job was queued again; see {@link #retryLast(long, String)}. */
    public boolean retryLast() {
        return retryLast(0, "").queued();
    }

    /** Remembers which direct job is current, so a Retry click cannot reach a job the owner never saw. */
    private void noteDirectStarted(long jobId, String tool) {
        lastDirect = new RetryPolicy.Last(jobId, tool, RetryPolicy.Ending.RUNNING);
    }

    /** Records how the remembered direct job ended; endings of other jobs leave it alone. */
    void noteDirectEnded(long jobId, RetryPolicy.Ending ending) {
        RetryPolicy.Last last = lastDirect;
        if (last == null || last.jobId() != jobId) return;
        lastDirect = new RetryPolicy.Last(jobId, last.tool(), ending);
    }

    /** A job that ended on its own: a success must not be replayed and a measured remainder changes the answer. */
    private void noteDirectEnded(long jobId, TaskStatus status, boolean retried, Optional<TaskWorkResult> workResult) {
        if (retried) return;
        RetryPolicy.Ending ending;
        if (status == TaskStatus.SUCCESS) ending = RetryPolicy.Ending.SUCCEEDED;
        else if (workResult != null
                && workResult.isPresent()
                && workResult.get().lines().stream().anyMatch(line -> line.verified() > 0))
            ending = RetryPolicy.Ending.PARTIAL;
        else ending = RetryPolicy.Ending.FAILED;
        noteDirectEnded(jobId, ending);
    }

    /** A job stopped from outside, before it could report an outcome. */
    void noteDirectCancelled(long jobId) {
        noteDirectEnded(jobId, RetryPolicy.Ending.FAILED);
    }

    public long enqueue(QueuedStep step, StepFactory factory) {
        return enqueue(step, factory, jobId -> {});
    }

    /**
     * The same enqueue with a callback that runs once the job exists and before it can start. A retry uses it to attach
     * the failed attempt's progress to the new job, which a synchronous start would otherwise overtake.
     */
    public long enqueue(QueuedStep step, StepFactory factory, java.util.function.LongConsumer prepare) {
        return inTransition(() -> enqueueActive(step, factory, prepare));
    }

    /** The invocation the runner is inside, so a job queued by a tool call can keep its provenance. */
    public LogContext currentLogContext() {
        return invocationContext;
    }

    /**
     * Runs one synchronous tool call under an explicit diagnostic scope and restores the previous scope afterwards,
     * even when it throws or re-enters. This is runner-local state owned by {@code DiagnosticToolExecutor}; it is not
     * a thread local and queued work never keeps it.
     */
    public ToolResult withLogContext(LogContext context, Supplier<ToolResult> body) {
        LogContext previous = invocationContext;
        invocationContext = context == null ? LogContext.NONE : context;
        try {
            return body.get();
        } finally {
            invocationContext = previous;
        }
    }

    private long enqueueActive(QueuedStep step, StepFactory factory, java.util.function.LongConsumer prepare) {
        syncSettings();
        stoppedByOrder = false;
        requireCreativeAuthorization(step.principal(), step.creativeSensitive());
        Job job = queueDriver.enqueue(step);
        if (invocationContext != LogContext.NONE) {
            job = queueDriver.queue().stampProvenance(job.id(), invocationContext);
        }
        queueDriver.addFactory(job.id(), factory);
        prepare.accept(job.id());
        noteDirectStarted(job.id(), job.tool());
        wakeQueue();
        if (activeTask() == null || activeTask().defaultActivity() || movementOrder(activeTask())) startNextQueued();
        return job.id();
    }

    public long enqueuePlan(String goal, List<QueuedStep> steps, List<StepFactory> stepFactories, PlanOptions options) {
        return enqueuePlan(goal, steps, stepFactories, options, id -> {});
    }
    /** {@code prepare} runs with the new plan id after it is queued but before any of its jobs can start. */
    public long enqueuePlan(
            String goal,
            List<QueuedStep> steps,
            List<StepFactory> stepFactories,
            PlanOptions options,
            java.util.function.LongConsumer prepare) {
        return inTransition(() -> enqueuePlanActive(goal, steps, stepFactories, options, prepare));
    }

    private long enqueuePlanActive(
            String goal,
            List<QueuedStep> steps,
            List<StepFactory> stepFactories,
            PlanOptions options,
            java.util.function.LongConsumer prepare) {
        syncSettings();
        stoppedByOrder = false;
        if (steps.size() != stepFactories.size())
            throw new IllegalArgumentException("steps and queueDriver.factories differ");
        for (QueuedStep step : steps) requireCreativeAuthorization(step.principal(), step.creativeSensitive());
        JobQueue.Added added = queueDriver.enqueuePlan(goal, steps, options);
        if (invocationContext != LogContext.NONE) {
            for (long jobId : added.jobIds()) queueDriver.queue().stampProvenance(jobId, invocationContext);
        }
        for (int i = 0; i < stepFactories.size(); i++)
            queueDriver.addFactory(added.jobIds().get(i), stepFactories.get(i));
        prepare.accept(added.planId());
        wakeQueue();
        if (activeTask() == null || activeTask().defaultActivity() || movementOrder(activeTask())) startNextQueued();
        return added.planId();
    }

    public long enqueuePlan(
            String goal, PlanDefinition definition, PlanOptions options, Map<String, PlanStepFactory> stepFactories) {
        return enqueuePlan(goal, definition, options, stepFactories, id -> {});
    }

    public long enqueuePlan(
            String goal,
            PlanDefinition definition,
            PlanOptions options,
            Map<String, PlanStepFactory> stepFactories,
            java.util.function.LongConsumer prepare) {
        return inTransition(() -> enqueuePlanActive(goal, definition, options, stepFactories, prepare));
    }

    private long enqueuePlanActive(
            String goal,
            PlanDefinition definition,
            PlanOptions options,
            Map<String, PlanStepFactory> stepFactories,
            java.util.function.LongConsumer prepare) {
        syncSettings();
        stoppedByOrder = false;
        for (PlanNode node : definition.nodes()) validateStructuredAuthorization(node);
        facts();
        // The queue clock, not the world clock: every progress guard of this plan measures the same ticks.
        long startTick = queueDriver.queue().clock();
        long startDistance = queueDriver.totalTravelledDistance();
        long planId = queueDriver.enqueueStructuredPlan(goal, definition, options, startTick, startDistance);
        queueDriver.addStructuredFactories(planId, stepFactories);
        prepare.accept(planId);
        wakeQueue();
        if (activeTask() == null || activeTask().defaultActivity() || movementOrder(activeTask())) startNextQueued();
        return planId;
    }

    public long enqueuePlan(
            PlanDefinition definition, PlanOptions options, Map<String, PlanStepFactory> stepFactories) {
        return enqueuePlan("", definition, options, stepFactories);
    }

    private void validateStructuredAuthorization(PlanNode node) {
        if (node instanceof PlanNode.Action action)
            requireCreativeAuthorization(
                    action.step().principal(), action.step().creativeSensitive());
        else if (node instanceof PlanNode.Conditional conditional) {
            conditional.thenNodes().forEach(this::validateStructuredAuthorization);
            conditional.elseNodes().forEach(this::validateStructuredAuthorization);
        } else ((PlanNode.Repeat) node).body().forEach(this::validateStructuredAuthorization);
    }

    public void wakeQueue() {
        queueDriver.resetAfterClear();
        queueDriver.clearFactoryForRemovedJobs();
    }

    public void registerFactory(long jobId, StepFactory factory) {
        queueDriver.addFactory(jobId, factory);
    }
    /** Starts a direct task, freezing an active queue job so it can resume afterwards. */
    @Override
    public int start(Task task, String toolName) {
        return start(task, toolName, null, false);
    }

    public int start(Task task, String toolName, Caller caller, boolean creativeSensitive) {
        return start(task, toolName, caller, creativeSensitive, ORIGIN_COMMAND);
    }

    /**
     * The same start, recording who asked for it: a command, the companion's own decision or the owner's menu. The
     * origin only labels the activation; it never changes what runs.
     */
    public int start(Task task, String toolName, Caller caller, boolean creativeSensitive, String origin) {
        return inTransition(() -> startActive(task, toolName, caller, creativeSensitive, origin));
    }

    private int startActive(Task task, String toolName, Caller caller, boolean creativeSensitive, String origin) {
        // New work given after a stop order releases the hold on goal nudges.
        stoppedByOrder = false;
        CreativeActionContext actionContext = actionContext(caller, creativeSensitive);
        requireCreativeAuthorization(actionContext == null ? null : actionContext.principal(), creativeSensitive);
        ActiveTask current = activeTask();
        if (current != null && current.jobId() > 0 && !current.interrupt()) {
            activeTasks.parkCurrent();
            // A frozen task keeps its own route and move-control command; the new task owns the body from its first
            // tick, so the old one must stop driving it here rather than when it is resumed.
            companion.withdrawMovement();
        } else if (current != null && current.defaultActivity()) clearDefaultActivity("replaced by a direct task");
        else if (current != null) cancelCurrent("replaced by a new task");
        return begin(task, toolName, task.emitsEvents(), false, caller, actionContext, creativeSensitive, origin);
    }

    public void restore(Task task) {
        restore(task, 0, 0);
    }

    public void restore(Task task, int elapsedActiveTicks) {
        restore(task, elapsedActiveTicks, 0);
    }

    /** Restores a task that keeps the active budget and timeout it had before the save. */
    public void restore(Task task, int elapsedActiveTicks, int timeoutSec) {
        beginRestored(task, elapsedActiveTicks, timeoutSec);
    }

    public void interrupt(Task task, String toolName) {
        interrupt(task, toolName, null, false);
    }

    public void interrupt(Task task, String toolName, Caller caller, boolean creativeSensitive) {
        interrupt(task, toolName, caller, creativeSensitive, ORIGIN_AUTONOMY);
    }

    /** The same interrupt, recording who asked for it; a reflex or the controller itself is not a command. */
    public void interrupt(Task task, String toolName, Caller caller, boolean creativeSensitive, String origin) {
        inTransition(() -> interruptActive(task, toolName, caller, creativeSensitive, origin));
    }

    private void interruptActive(Task task, String toolName, Caller caller, boolean creativeSensitive, String origin) {
        CreativeActionContext actionContext = actionContext(caller, creativeSensitive);
        requireCreativeAuthorization(actionContext == null ? null : actionContext.principal(), creativeSensitive);
        ActiveTask current = activeTask();
        if (current != null && current.interrupt()) {
            cancelCurrent("replaced by urgent task");
        } else if (current != null && current.jobId() > 0) {
            activeTasks.parkCurrent();
            companion.withdrawMovement();
        } else if (current != null && current.defaultActivity()) clearDefaultActivity("replaced by an urgent task");
        else if (current != null) cancelCurrent("interrupted by urgent task");
        begin(task, toolName, task.emitsEvents(), true, caller, actionContext, creativeSensitive, origin);
    }

    public void stop(String reason) {
        mutations.stop(reason);
    }

    public void stopWithoutCleanup(String reason) {
        mutations.stopWithoutCleanup(reason);
    }

    /** Cancels stale work during a capability transition without reporting task failures to the brain. */
    public void cancelForCapabilityChange() {
        mutations.cancelForCapabilityChange();
    }

    public void stopAll(String reason) {
        mutations.stopAll(reason);
    }

    public String clearQueue(String reason) {
        return mutations.clearQueue(reason);
    }

    public void cancelJob(long id, String reason) {
        mutations.cancelJob(id, reason);
    }

    public JobQueue.Result skipJob(long id) {
        return mutations.skipJob(id);
    }

    public void cancelPlan(long id, String reason) {
        mutations.cancelPlan(id, reason);
    }

    public Optional<String> stopNamed(String name, String reason) {
        return mutations.stopNamed(name, reason);
    }

    public void tick() {
        long workStart = diagnosticClock.nanoTime();
        reportClockGap();
        refreshMaterialReserve();
        inTransition(this::tickActive);
        queueDriver.rememberTravelled();
        lastTickWorkNanos = Math.max(0L, diagnosticClock.nanoTime() - workStart);
    }

    /**
     * Recomputes what the remaining queued work still needs and hands it to the companion. Transitions and a slow
     * heartbeat only: composing it every tick would scan the queue and the loot tables sixty times a second.
     */
    private void refreshMaterialReserve() {
        int taskId = currentId();
        long now = companion.level().getGameTime();
        if (taskId == materialReserveTaskId && now - materialReserveTick < MATERIAL_RESERVE_INTERVAL) {
            return;
        }
        materialReserveTaskId = taskId;
        materialReserveTick = now;
        companion.setMaterialReserve(composeMaterialReserve());
    }

    /** The plan's remaining steps and the running task's own need, the larger of the two per item. */
    private dev.friendai.foundation.spatial.MaterialReserve composeMaterialReserve() {
        java.util.List<QueuedStep> remaining = new java.util.ArrayList<>();
        for (Job job : queueDriver.queue().jobs()) {
            if (job.state() == JobState.DONE
                    || job.state() == JobState.FAILED
                    || job.state() == JobState.SKIPPED
                    || job.state() == JobState.CANCELLED) {
                continue;
            }
            remaining.add(new QueuedStep(job.tool(), job.args(), null, null, null, null, 1, null));
        }
        boolean hasLevel = companion.level() instanceof ServerLevel;
        java.util.Map<String, Integer> planNeeds = dev.friendai.execution.queue.PlanMaterials.needs(
                remaining,
                hasLevel
                        ? dev.friendai.world.movement.PlanMaterialSource.forLevel((ServerLevel) companion.level())
                        : null);
        // A step that names bread will bake it from wheat: the ingredients it consumes are committed too, so a
        // reflex or another task cannot spend them before the step runs. One recipe level; the named output is
        // already in the plan share above.
        planNeeds = withIngredients(planNeeds, remaining, hasLevel ? (ServerLevel) companion.level() : null);
        java.util.Map<String, Integer> taskNeeds = java.util.Map.of();
        java.util.Map<String, Integer> travelNeeds = java.util.Map.of();
        ActiveTask active = activeTask();
        if (active != null) {
            taskNeeds = active.task().materialNeeds(context());
            travelNeeds = active.task().travelMaterialNeeds(context());
        }
        dev.friendai.foundation.spatial.MaterialReserve composed =
                dev.friendai.foundation.spatial.MaterialReserve.compose(planNeeds, taskNeeds, travelNeeds);
        if (!(companion.level() instanceof ServerLevel level) || composed.isEmpty()) {
            return composed;
        }
        // A task names the block it is sent for; what that block yields is what the tool needs.
        var source = dev.friendai.world.movement.PlanMaterialSource.forLevel(level);
        java.util.Map<String, Integer> workWithDrops = withDrops(source, composed.workAsMap());
        java.util.Map<String, Integer> travelWithDrops = withDrops(source, composed.travelAsMap());
        return dev.friendai.foundation.spatial.MaterialReserve.compose(
                workWithDrops, java.util.Map.of(), travelWithDrops);
    }

    /** Adds the carried ingredients the remaining steps will consume to the plan's own named needs. */
    private java.util.Map<String, Integer> withIngredients(
            java.util.Map<String, Integer> planNeeds, java.util.List<QueuedStep> remaining, ServerLevel level) {
        if (level == null || remaining.isEmpty()) {
            return planNeeds;
        }
        java.util.Set<String> carried = new java.util.HashSet<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            var stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty()) {
                carried.add(net.minecraft.core.registries.BuiltInRegistries.ITEM
                        .getKey(stack.getItem())
                        .toString());
            }
        }
        if (!companion.getMainHandItem().isEmpty()) {
            carried.add(net.minecraft.core.registries.BuiltInRegistries.ITEM
                    .getKey(companion.getMainHandItem().getItem())
                    .toString());
        }
        if (carried.isEmpty()) {
            return planNeeds;
        }
        java.util.Map<String, Integer> ingredients;
        try {
            ingredients = dev.friendai.features.crafting.PlanIngredients.committed(
                    remaining, dev.friendai.features.crafting.minecraft.RecipeIndex.of(level), carried);
        } catch (RuntimeException unavailable) {
            // A reserve is an optimisation of safety, not a gate: a recipe index that cannot be read leaves the
            // named needs as they are rather than failing the tick.
            return planNeeds;
        }
        if (ingredients.isEmpty()) {
            return planNeeds;
        }
        java.util.Map<String, Integer> merged = new java.util.LinkedHashMap<>(planNeeds);
        ingredients.forEach((id, count) -> merged.merge(
                id, count, (named, ingredient) -> (int) Math.min(Integer.MAX_VALUE, (long) named + ingredient)));
        return merged;
    }

    private static java.util.Map<String, Integer> withDrops(
            dev.friendai.world.movement.PlanMaterialSource source, java.util.Map<String, Integer> needs) {
        java.util.Map<String, Integer> expanded = new java.util.LinkedHashMap<>(needs);
        for (java.util.Map.Entry<String, Integer> entry : needs.entrySet()) {
            for (String item : source.itemsFor(entry.getKey())) {
                expanded.merge(item, entry.getValue(), Math::max);
            }
        }
        return expanded;
    }

    /**
     * One clock.gap per observed gap over a second. A pause menu is the one cause the runner can name from evidence
     * outside its own tick; everything else stays unknown instead of being inferred.
     */
    private void reportClockGap() {
        long now = diagnosticClock.wallMillis();
        long pausedTotal = IntegratedPauseWatch.pausedMillisAt(now);
        long pausedMs = Math.max(0L, pausedTotal - lastPausedMillis);
        lastPausedMillis = pausedTotal;
        if (lastTickWall > 0L) {
            long gap = now - lastTickWall;
            if (gap > ClockGapPolicy.THRESHOLD_MS && !clockGapReported) {
                clockGapReported = true;
                ActiveTask interrupted = activeTask();
                if (interrupted == null) interrupted = frozenTask();
                long workMs = lastTickWorkNanos / 1_000_000L;
                String reason = ClockGapPolicy.reason(gap, workMs, pausedMs);
                Map<String, String> facts = new java.util.LinkedHashMap<>();
                facts.put("workMs", Long.toString(workMs));
                facts.put("pausedMs", Long.toString(pausedMs));
                TaskLogEvent event;
                if (interrupted == null) {
                    event = TaskLogEvents.clockGap(LogContext.NONE, gap, reason, facts);
                } else {
                    String phase = interrupted.task().debugStatus();
                    if (phase == null || phase.isBlank())
                        phase = interrupted.task().describe();
                    ExecutionTiming.Snapshot measured = interrupted.timing().snapshot();
                    facts.put("tool", interrupted.toolName());
                    facts.put("task", Integer.toString(interrupted.id()));
                    facts.put("plan", Long.toString(interrupted.planId()));
                    facts.put("job", Long.toString(interrupted.jobId()));
                    facts.put("phase", phase == null ? "" : phase);
                    facts.put("taskTickMs", Long.toString(measured.tickNanos() / 1_000_000L));
                    facts.put("activeTicks", Long.toString(measured.activeTicks()));
                    facts.put("heldTicks", Long.toString(measured.heldTicks()));
                    event = TaskLogEvents.clockGap(interrupted.logContext(), gap, reason, facts);
                }
                emit(sink -> sink.onDiagnostic(event));
            } else if (gap <= ClockGapPolicy.THRESHOLD_MS) {
                clockGapReported = false;
            }
        }
        lastTickWall = now;
    }

    public void releaseAllHolds() {
        holds.closeAll();
    }

    private void tickActive() {
        syncSettings();
        revalidateCreativeHover();
        clearIssuedInterrupt();
        if (paused || suspended || held()) {
            if (activeTasks.currentActive() != null || activeTasks.frozenActive() != null) {
                activeTasks.recordHoldTick();
            }
            return;
        }
        if (activeTask() != null && activeTask().defaultActivity() && !mayFollowOwner.getAsBoolean())
            clearDefaultActivity("the companion may not follow the owner now");
        queueDriver.advanceClock();
        reconcileRepairs();
        expireDeadlines();
        if (queueDriver.queue().clock() % POLL_INTERVAL_TICKS == 0
                && companion.owner().isPresent()) {
            queueDriver.remindDecisions();
        }
        boolean hasStructuredPlan = false;
        for (PlanRecord plan : queueDriver.queue().plans())
            if (plan.cursor() != null && !plan.cursor().stack().isEmpty()) {
                hasStructuredPlan = true;
                break;
            }
        if (hasStructuredPlan) {
            queueDriver.refreshFacts(companion);
        }
        // A save may carry more than one activation; as the body frees, the next one starts with its own budget.
        if (activeTask() == null && hasPendingRestored()) startPendingRestoredTask();
        if (activeTask() == null) {
            if (frozenTask() != null) {
                if (!anyParkedMayRun()) pollQueue();
                else resumeFrozen();
            } else if (!pollQueue()) startDefault();
            return;
        }
        if ((activeTask().defaultActivity() || movementOrder(activeTask())) && pollQueue()) return;
        ActiveTask active = activeTask();
        // Polling can clear the follow before discovering every candidate is waiting for stock.
        if (active == null) {
            startDefault();
            return;
        }
        if (active.planId() > 0)
            queueDriver
                    .queue()
                    .plan(active.planId())
                    .filter(p -> p.cursor() != null)
                    .ifPresent(this::planFacts);
        // A pause or deferral of the work that is already running stops it at its next tick boundary, so no further
        // placement, withdrawal or block change happens under a hold the owner has already asked for.
        if (heldByOwner(active)) {
            activeTasks.parkCurrent();
            activeTasks.recordHoldTick();
            companion.withdrawMovement();
            resumeFrozen();
            return;
        }
        if (active.creativeSensitive()
                && companion.creativeMode()
                && !CreativeModeService.isActionAuthorized(
                        companion, active.creativeActionContext(), CreativeAction.WORLD_CHANGING_TASK)) {
            cancelForCapabilityChange();
            return;
        }
        Optional<ActiveTaskController.Completion> completion = activeTasks.tick(context(active));
        if (completion.isPresent()) {
            ActiveTaskController.Completion result = completion.get();
            completeActive(
                    result.active(),
                    result.status(),
                    result.disposition(),
                    result.summary(),
                    result.workResult(),
                    result.crashed());
        } else if (activeTask() == active) maybeNoticeBlocked();
    }

    /**
     * Records how long an issued interrupt waited once nothing is running or queued. Runs every tick, so it moves a
     * long-blocked stop onto the interrupt counter only when the wait really ended; no allocation either way.
     */
    private void clearIssuedInterrupt() {
        if (!metrics.interruptPending() || hasWork()) return;
        metrics.interruptCleared(companion.level().getGameTime());
    }

    private void revalidateCreativeHover() {
        if (!companion.creativeMode() || companion.creativeLanding() || !companion.isNoGravity()) return;
        if (currentCreativeActionAllowed(CreativeAction.FLIGHT)
                || CreativeModeService.ownerMayUsePassiveFlight(companion)) return;
        companion.endCreativeFlight(false);
        companion.getNavigation().stop();
    }

    private void completeActive(
            ActiveTask active,
            TaskStatus status,
            TaskDisposition disposition,
            String summary,
            Optional<TaskWorkResult> workResult,
            boolean crashed) {
        String result = summary == null ? active.task().resultSummary() : summary;
        // The face answers what the work cost: a finished job pulses pleased, a failed one displeased. Danger and
        // combat
        // still win inside the model, and a cancellation is not an outcome, so it never colours the face.
        companion.noteTaskOutcome(status == TaskStatus.SUCCESS);
        // One place per finished task: a thing the companion built, farmed or mined is worth remembering itself.
        if (status == TaskStatus.SUCCESS && events.hasSink()) {
            PlaceCandidate candidate = active.task().placeCandidate();
            if (candidate != null) emit(sink -> sink.onPlace(candidate, active.toolName()));
        }
        if (isDeliveryRecovery(active.task())) {
            // The trip settled, so the same delivery must recheck its stock before an outcome can be reported.
            queueDriver.requeue(active.jobId());
            startNextOrDefault();
            return;
        }
        if (active.interrupt()) {
            if (active.jobId() > 0 && active.planId() == 0) noteDirectCancelled(active.jobId());
            // The job is cancelled, not failed: a queue retry cannot reach it, so its progress would only linger.
            retryCheckpoints.drop(active.jobId());
            if (active.emit())
                emit(sink -> sink.onFinished(
                        active.id(),
                        active.planId(),
                        active.toolName(),
                        disposition,
                        result,
                        workResult,
                        active.execution()));
            resumeFrozen();
            return;
        }
        if (active.jobId() > 0) {
            boolean retried = false;
            if (status == TaskStatus.SUCCESS) queueDriver.finish(active.jobId(), result);
            else retried = queueDriver.fail(active.jobId(), result).retried();
            // Kept on every failure, retried by the queue or not: a job that settled FAILED can still be retried by the
            // owner, and that retry must deliver the batch this attempt already withdrew.
            if (status != TaskStatus.SUCCESS) rememberRetry(active, crashed);
            else retryCheckpoints.drop(active.jobId());
            if (active.planId() == 0) noteDirectEnded(active.jobId(), status, retried, workResult);
            if (!retried)
                emit(sink -> sink.onJobFinished(
                        active.jobId(),
                        active.planId(),
                        active.toolName(),
                        disposition,
                        result,
                        active.execution(),
                        workResult));
            if (active.planId() == 0) {
                if (!retried) {
                    if (active.task().emitsEvents())
                        emit(sink -> sink.onFinished(
                                active.id(),
                                active.planId(),
                                active.toolName(),
                                disposition,
                                result,
                                workResult,
                                active.execution()));
                    // A job that keeps a failed attempt's progress stays listed: its row and its entry are what let the
                    // owner look at the world and decide whether to ask for it again.
                    if (!retryCheckpoints.peek(active.jobId()).isPresent()) queueDriver.remove(active.jobId());
                }
            } else if (isStructuredPlan(active.planId())) {
                if (!retried) {
                    if (status == TaskStatus.SUCCESS)
                        queueDriver.advanceStructuredPlan(
                                active.planId(), new PlanInterpreter.ActionResult.Succeeded());
                    else
                        handleStructuredActionFailure(active.planId(), active.jobId(), result, disposition, workResult);
                }
            } else if (queueDriver.queue().planStatus(active.planId()) == PlanStatus.NEEDS_DECISION) {
                queueDriver.markAwaitingDecision(active.planId());
                queueDriver.notifyBlocked(active.planId(), active.jobId(), result, workResult);
            } else if (queueDriver.queue().planStatus(active.planId()) == PlanStatus.DONE
                    || queueDriver.queue().planStatus(active.planId()) == PlanStatus.FAILED)
                queueDriver.finishPlan(
                        active.planId(),
                        QueueText.planSummary(queueDriver.queue(), active.planId()),
                        queueDriver.queue().planStatus(active.planId()) == PlanStatus.DONE
                                ? TaskDisposition.SUCCESS
                                : disposition,
                        workResult);
        } else if (active.emit())
            emit(sink -> sink.onFinished(
                    active.id(),
                    active.planId(),
                    active.toolName(),
                    disposition,
                    result,
                    workResult,
                    active.execution()));
        if (frozenTask() != null) {
            resumeFrozen();
            return;
        }
        if (!startNextQueued()) startDefault();
    }

    int begin(Task task, String name, boolean emit, boolean interrupt) {
        return begin(task, name, emit, interrupt, null, null, false);
    }

    private int begin(
            Task task,
            String name,
            boolean emit,
            boolean interrupt,
            Caller caller,
            CreativeActionContext actionContext,
            boolean creativeSensitive) {
        return begin(task, name, emit, interrupt, caller, actionContext, creativeSensitive, 0, 0, ORIGIN_COMMAND);
    }

    /** Starts a restored task whose activation keeps the active budget it already spent before the save. */
    private int beginRestored(Task task, int elapsedActiveTicks, int timeoutSec) {
        return begin(
                task, task.type(), false, false, null, null, false, elapsedActiveTicks, timeoutSec, ORIGIN_RESTORE);
    }

    private int begin(
            Task task,
            String name,
            boolean emit,
            boolean interrupt,
            Caller caller,
            CreativeActionContext actionContext,
            boolean creativeSensitive,
            String origin) {
        return begin(task, name, emit, interrupt, caller, actionContext, creativeSensitive, 0, 0, origin);
    }

    private int begin(
            Task task,
            String name,
            boolean emit,
            boolean interrupt,
            Caller caller,
            CreativeActionContext actionContext,
            boolean creativeSensitive,
            int elapsedActiveTicks,
            int timeoutSec,
            String origin) {
        ServerSettings settings = settingsSupplier.get();
        TaskStartContext start = new TaskStartContext(
                name,
                caller,
                actionContext,
                emit,
                false,
                interrupt,
                activeTasks.allocateId(emit),
                0,
                0,
                creativeSensitive,
                settings,
                baseContext(),
                invocationContext,
                origin);
        try {
            return activeTasks.start(task, start, elapsedActiveTicks, timeoutSec);
        } catch (RuntimeException e) {
            LOGGER.warn("Task {} failed to start", name, e);
            if (emit) emit(sink -> sink.onFinished(start.id(), name, TaskStatus.FAILED, activeTasks.crashSummary(e)));
            if (interrupt) resumeFrozen();
            else startNextOrDefault();
            return start.id();
        }
    }

    void cancelCurrent(String reason) {
        ActiveTask a = activeTask();
        if (a == null) return;
        activeTasks.stop(new StopRequest(reason), baseContext());
        if (a.jobId() > 0) {
            queueDriver.cancelJob(a.jobId());
            if (a.planId() == 0) noteDirectCancelled(a.jobId());
            emit(sink -> sink.onJobFinished(
                    a.jobId(), a.planId(), a.toolName(), TaskDisposition.CANCELLED, reason, a.execution()));
            if (a.planId() == 0 && a.emit())
                emit(sink -> sink.onCancelled(a.id(), a.execution(), a.toolName(), reason));
        } else if (a.emit()) emit(sink -> sink.onCancelled(a.id(), a.execution(), a.toolName(), reason));
    }

    /**
     * Stops the idle follow because real work needs the body. The reason is the one the {@code task.cancel} record
     * carries, so it names the cause instead of a placeholder.
     */
    void clearDefaultActivity(String reason) {
        activeTasks.stop(new StopRequest(reason), baseContext());
    }
    /** Idle-time start attempt, throttled so a blocked queue is not re-scanned every tick. */
    private boolean pollQueue() {
        if ((queueDriver.queue().jobCount() == 0
                        && queueDriver.queue().plans().stream().noneMatch(plan -> plan.cursor() != null))
                || !queueDriver.pollDue()) return false;
        boolean started = startNextQueued();
        if (!started) queueDriver.deferNextPoll(POLL_INTERVAL_TICKS);
        return started;
    }

    GuardFacts facts() {
        return queueDriver.refreshFacts(companion);
    }

    GuardFacts planFacts(PlanRecord plan) {
        return queueDriver.refreshPlanFacts(companion, plan);
    }

    TaskContext queueTaskContext(CreativeActionContext actionContext) {
        return context(settingsSupplier.get(), actionContext);
    }

    ServerSettings settings() {
        return settingsSupplier.get();
    }

    boolean isStructuredPlan(long planId) {
        return queueDriver.isStructuredPlan(planId);
    }

    private boolean startNextQueued() {
        return startNextQueued(0, Set.of());
    }

    /**
     * One scheduler step settles at most {@link #MAX_ACTIVATION_SETTLEMENTS} refusing jobs; the rest wait for the next
     * poll. A queue full of jobs that cannot start must not keep one tick busy.
     */
    private boolean startNextQueued(int settled, Set<Long> waiting) {
        if (settled >= MAX_ACTIVATION_SETTLEMENTS) {
            queueDriver.deferNextPoll(POLL_INTERVAL_TICKS);
            return false;
        }
        if ((queueDriver.queue().jobCount() == 0
                        && queueDriver.queue().plans().stream().noneMatch(plan -> plan.cursor() != null))
                || paused
                || suspended
                || held()) return false;
        expireDeadlines();
        Optional<Job> candidate = queueDriver.nextReady(waiting);
        if (candidate.isEmpty()) {
            if (tryIdleRepair()) return startNextQueued(settled + 1, waiting);
            maybeNoticeBlocked();
            return false;
        }
        if (activeTask() != null && activeTask().defaultActivity()) clearDefaultActivity("replaced by queued work");
        else if (activeTask() != null && movementOrder(activeTask())) clearDefaultActivity("replaced by queued work");
        else if (activeTask() != null) return false;
        Job job = candidate.get();
        StepFactory factory = queueDriver.factory(job.id());
        if (factory == null) {
            // A factory that is not registered cannot appear later, so the job ends on its first attempt.
            String reason = "task factory is unavailable for " + job.tool();
            queueDriver.failPermanently(job.id(), reason);
            refuseActivation(job, reason, TaskDisposition.FAILED);
            if (isStructuredPlan(job.planId())) {
                queueDriver.cancelPlan(job.planId());
                queueDriver.finishPlan(job.planId(), reason, false);
            } else if (job.planId() > 0) {
                queueDriver.reportWaiting(job.planId(), job.id(), reason);
            }
            return startNextQueued(settled + 1, waiting);
        }
        CreativeActionContext actionContext = actionContext(job.principal(), job.creativeSensitive());
        if (companion.creativeMode()
                && job.creativeSensitive()
                && !CreativeModeService.isActionAuthorized(
                        companion, actionContext, CreativeAction.WORLD_CHANGING_TASK)) {
            cancelForCapabilityChange();
            return false;
        }
        TaskContext authorizationContext = new TaskContext(
                companion, (ServerLevel) companion.level(), this, actionContext, settingsSupplier.get());
        // Free time never builds while the owner has that switched off. The step is dropped rather than deferred,
        // because a plan the owner did not write cannot be repaired behind their back; the refusal is recorded so the
        // shift and the history say why it stopped. Owner work passes through untouched.
        if (!queueDriver.autonomyAllows(job.planId(), job.tool(), builds(job.tool()))) {
            String refusal = dev.friendai.agent.autonomy.AutonomousWork.refusal(job.tool());
            queueDriver.cancelJob(job.id(), refusal);
            refuseActivation(job, refusal, TaskDisposition.CANCELLED);
            if (isStructuredPlan(job.planId())) queueDriver.cancelPlan(job.planId());
            if (job.planId() > 0) queueDriver.finishPlan(job.planId(), refusal, false);
            return startNextQueued(settled + 1, waiting);
        }
        String revoked = "access to " + job.tool() + " was revoked before the action started";
        if (isStructuredPlan(job.planId())) {
            PlanStepFactory planFactory = queueDriver.planFactory(job.planId(), job.tool());
            if (planFactory == null || !planFactory.authorized(authorizationContext, step(job))) {
                queueDriver.cancelPlan(job.planId());
                refuseActivation(job, revoked, TaskDisposition.CANCELLED);
                queueDriver.finishPlan(job.planId(), revoked, false);
                return startNextQueued(settled + 1, waiting);
            }
        } else if (!factory.authorized(authorizationContext)) {
            // Deterministic refusal: retrying with the same principal would only fail again.
            queueDriver.cancelJob(job.id(), revoked);
            refuseActivation(job, revoked, TaskDisposition.CANCELLED);
            if (job.planId() > 0) queueDriver.finishPlan(job.planId(), revoked, false);
            return startNextQueued(settled + 1, waiting);
        }
        if (job.planId() == 0) {
            lastStarted = new Started(job.id(), step(job), factory, job.diagnostic());
            noteDirectStarted(job.id(), job.tool());
        }
        // The previous attempt may have committed part of its work: continue from its checkpoint, never repeat it.
        Optional<RetryCheckpoints.Entry> pending = retryCheckpoints.take(job.id(), fingerprint(job.args()));
        Task resumed = null;
        if (pending.isPresent()) {
            boolean committing = commitsWorldEffects.test(job.tool());
            if (pending.get().resumable() && retryRestore != null)
                resumed = retryRestore
                        .restore(pending.get().state(), authorizationContext)
                        .orElse(null);
            if (resumed == null && RetryResume.unreadable(committing) == RetryResume.Action.ASK) {
                // The saved progress cannot be read, so a repeat could apply its committed effects twice.
                String blocked = Job.UNREADABLE_PROGRESS_RESULT;
                queueDriver.cancelJob(job.id(), blocked);
                refuseActivation(job, blocked, TaskDisposition.CANCELLED);
                if (isStructuredPlan(job.planId()))
                    handleStructuredActionFailure(job.planId(), job.id(), blocked, TaskDisposition.CANCELLED);
                return startNextQueued(settled + 1, waiting);
            }
        }
        try {
            ServerSettings settings = settingsSupplier.get();
            TaskContext activationContext =
                    new TaskContext(companion, (ServerLevel) companion.level(), this, actionContext, settings);
            Task task = resumed != null ? resumed : factory.create(activationContext);
            if (resumed == null) {
                switch (repairMissingQueuedStock(job, task, activationContext)) {
                    case RECOVERING -> {
                        return true;
                    }
                    case QUEUE_CHANGED -> {
                        return startNextQueued(settled + 1, waiting);
                    }
                    case WAITING -> {
                        var skipped = waiting.isEmpty() ? new java.util.HashSet<Long>() : waiting;
                        skipped.add(job.id());
                        return startNextQueued(settled, skipped);
                    }
                    case READY -> {}
                }
            }
            queueDriver.markRunning(job.id());
            queueDriver.removeAwaitingDecision(job.planId());
            startQueuedTask(job, task, activationContext, resumed == null ? "activation" : "resume", 0, 0);
            queueDriver.resetBlockedClock();
            return true;
        } catch (RuntimeException e) {
            String reason = e instanceof IllegalArgumentException ? e.getMessage() : activeTasks.crashSummary(e);
            var failed = queueDriver.fail(job.id(), reason);
            if (!failed.retried()) {
                // A failed start is a refusal nobody else publishes: the task never ran a tick, so the running-task
                // path has no outcome for it and the retry button has nothing to replay.
                refuseActivation(job, reason, TaskDisposition.FAILED);
            }
            if (!failed.retried() && isStructuredPlan(job.planId()))
                handleStructuredActionFailure(job.planId(), job.id(), reason);
            else if (!failed.retried() && job.planId() > 0) {
                if (queueDriver.queue().planStatus(job.planId()) == PlanStatus.NEEDS_DECISION) {
                    queueDriver.markAwaitingDecision(job.planId());
                    queueDriver.notifyBlocked(job.planId(), job.id(), reason);
                } else if (queueDriver.queue().planStatus(job.planId()) == PlanStatus.FAILED)
                    queueDriver.finishPlan(job.planId(), reason, false);
            }
            return startNextQueued(settled + 1, waiting);
        }
    }

    private static boolean isDeliveryRecovery(Task task) {
        return task instanceof RecoverDropsTask recovery && recovery.deliveryDeathTick() >= 0;
    }

    private boolean claimDeliveryRecovery(Task task) {
        if (!(task instanceof RecoverDropsTask recovery) || recovery.deliveryDeathTick() < 0) return false;
        attemptedDeliveryDropRecovery = Math.max(attemptedDeliveryDropRecovery, recovery.deliveryDeathTick());
        return true;
    }

    private void startQueuedTask(Job job, Task task, TaskContext context, String origin, int elapsed, int timeout) {
        boolean recovery = claimDeliveryRecovery(task);
        activeTasks.start(
                task,
                new TaskStartContext(
                        recovery ? RecoverDropsTask.TYPE : job.tool(),
                        callerFor(job.principal()),
                        context.creativeActionContext(),
                        !recovery,
                        false,
                        false,
                        (int) job.id(),
                        job.id(),
                        job.planId(),
                        job.creativeSensitive(),
                        context.serverSettings(),
                        context,
                        origin.equals(ORIGIN_RESTORE) ? LogContext.NONE : job.diagnostic(),
                        origin),
                elapsed,
                timeout);
    }

    /**
     * Whether a tool raises, places or clears construction. Read from the catalog group the tool registered with, so a
     * building tool the runtime has not seen yet is still recognised once it is.
     */
    private boolean builds(String tool) {
        if (markedBuildingTools.contains(tool)) return true;
        dev.friendai.agent.tools.ToolGroup group = buildToolGroups.get(tool);
        return dev.friendai.agent.plan.PlannerScope.builds(tool, group);
    }

    /** Activation refusals one scheduler step may settle before the rest wait for the next poll. */
    private static final int MAX_ACTIVATION_SETTLEMENTS = 8;

    /**
     * One terminal outcome for a queued job that never produced a running task, through the same sink a finished task
     * uses. Without it a refusal that arrives after a tool already returned the job id leaves no history row and never
     * reaches the model. A direct job has no plan boundary to carry it, so its row is the only trace and the job leaves
     * the queue right away.
     */
    private void refuseActivation(Job job, String reason, TaskDisposition disposition) {
        String bounded = QueueText.truncate(reason, QueueText.MAX_BLOCKED_REASON);
        emit(sink ->
                sink.onJobFinished(job.id(), job.planId(), job.tool(), disposition, bounded, 0L, Optional.empty()));
        if (job.planId() == 0) {
            noteDirectEnded(job.id(), RetryPolicy.Ending.REFUSED);
            emit(sink -> sink.onFinished((int) job.id(), 0L, job.tool(), disposition, bounded, Optional.empty(), 0L));
            queueDriver.remove(job.id());
        }
    }

    private void handleStructuredActionFailure(long planId, long jobId, String reason) {
        queueDriver.handleStructuredActionFailure(planId, jobId, reason);
    }

    private void handleStructuredActionFailure(long planId, long jobId, String reason, TaskDisposition disposition) {
        queueDriver.handleStructuredActionFailure(planId, jobId, reason, disposition);
    }

    private void handleStructuredActionFailure(
            long planId, long jobId, String reason, TaskDisposition disposition, Optional<TaskWorkResult> workResult) {
        queueDriver.handleStructuredActionFailure(planId, jobId, reason, disposition, workResult);
    }

    private static QueuedStep step(Job job) {
        return QueueDriver.step(job);
    }

    private void maybeNoticeBlocked() {
        queueDriver.maybeNoticeBlocked(
                facts(),
                settingsSupplier.get().tasks().queueBlockedNoticeSec() * 20,
                activeTask() != null && activeTask().jobId() > 0);
    }

    void publishPlanBlocked(
            long plan,
            String goal,
            long jobId,
            String tool,
            String reason,
            int remaining,
            boolean remainingExact,
            Optional<TaskWorkResult> workResult,
            boolean reportOnly) {
        emit(sink ->
                sink.onPlanBlocked(plan, goal, jobId, tool, reason, remaining, remainingExact, workResult, reportOnly));
    }

    void publishPlanDecisionReminder(PlanRecord plan, long jobId, String reason, BooleanSupplier stillWaiting) {
        emit(sink -> sink.onPlanDecisionReminder(plan.id(), jobId, plan.goal(), reason, stillWaiting));
    }

    void publishPlanFinished(
            long id, String goal, TaskDisposition disposition, String summary, Optional<TaskWorkResult> workResult) {
        emit(sink -> sink.onPlanFinished(id, goal, disposition, summary, workResult));
    }

    private void expireDeadlines() {
        for (long id : queueDriver.expiredPlans()) {
            ActiveTask a = activeTask();
            ActiveTask frozen = frozenTask();
            StopRequest deadline = new StopRequest("ran out of time");
            if (frozen != null && frozen.planId() == id) {
                publishPlanTimeout(activeTasks.timeoutFrozen(frozen.jobId(), deadline, context(frozen)));
            }
            if (a != null && a.planId() == id) {
                Task cleanup = a.task().cleanupAfterCancel(context());
                activeTasks.timeout(deadline, context(a)).ifPresent(this::publishPlanTimeout);
                queueDriver.cancelPlanAndFinish(id, "ran out of time", TaskDisposition.TIMED_OUT);
                if (cleanup != null) begin(cleanup, "scaffold_cleanup", false, false);
                continue;
            }
            queueDriver.cancelPlanAndFinish(id, "ran out of time", TaskDisposition.TIMED_OUT);
        }
    }

    private void publishPlanTimeout(ActiveTaskController.Completion completion) {
        ActiveTask expired = completion.active();
        queueDriver.failPermanently(expired.jobId(), completion.summary());
        emit(sink -> sink.onJobFinished(
                expired.jobId(),
                expired.planId(),
                expired.toolName(),
                completion.disposition(),
                completion.summary(),
                expired.execution(),
                completion.workResult()));
    }

    void publishQueuedCancellation(Job job, String reason) {
        if (job == null) return;
        emit(sink -> sink.onDiagnostic(TaskLogEvents.queuedCancelEvent(job.diagnostic(), job.tool(), reason)));
        if (job.planId() == 0) {
            noteDirectCancelled(job.id());
            emit(sink -> sink.onCancelled((int) job.id(), 0, job.tool(), reason));
        } else {
            emit(sink -> sink.onJobFinished(job.id(), job.planId(), job.tool(), TaskDisposition.CANCELLED, reason, 0));
        }
    }

    /**
     * Settles the activations that gave up the body and hands the body to the next thing that may run it. Each parked
     * activation belongs to one job and is judged by that job's state: a job the queue no longer has, or that is no
     * longer RUNNING, leaves its task stopped; a job the owner holds stays parked and lets unrelated ready work use
     * the body; a job that may run again is resumed with the budget it had already spent. At most one activation is
     * resumed per transition, because the body is one.
     */
    void resumeFrozen() {
        for (ActiveTaskController.Parked entry : activeTasks.allParked()) {
            ActiveTask old = entry.task();
            Job frozenJob = queueDriver.queue().job(old.jobId()).orElse(null);
            if (frozenJob == null || frozenJob.state() != JobState.RUNNING) {
                if (old.planId() == 0) noteDirectCancelled(old.jobId());
                activeTasks.stopFrozen(old.jobId(), new StopRequest("frozen task is no longer queued"), context(old));
                continue;
            }
            if (!stillAuthorized(frozenJob)) {
                // Revoked work is settled here rather than resumed: a preempting task must not hand the grant back.
                mutations.cancelJob(old.jobId(), REVOKED);
                continue;
            }
            if (QueuePolicy.held(queueDriver.queue(), frozenJob, facts())) {
                // The owner parked this action; it keeps its place until the hold is released, and unrelated ready
                // work may use the body meanwhile.
                continue;
            }
            if (activeTask() != null) return; // One body: another activation keeps it.
            activeTasks.resumeFrozen(activeTasks.takeFrozen(old.jobId()));
            return;
        }
        if (activeTask() == null && frozenTask() != null) {
            // Every remaining activation is held: the companion does not take up the follow, which would walk it away
            // from work the owner parked. Unrelated ready work may still use the body.
            startNextQueued();
            return;
        }
        if (activeTask() == null) startNextOrDefault();
    }

    /**
     * Rechecks the grant behind running, frozen and restored work after a trust change, so work admitted under the old
     * grant cannot keep changing the world. Work that keeps its grant is untouched and the queue carries on.
     */
    public void revalidateAuthority() {
        inTransition(() -> {
            for (ActiveTask task : revalidatedTasks()) {
                if (task == null || task.jobId() == 0) continue;
                Job job = queueDriver.queue().job(task.jobId()).orElse(null);
                if (job != null && !stillAuthorized(job)) mutations.cancelJob(task.jobId(), REVOKED);
            }
            for (RestoredActivation activation : java.util.List.copyOf(pendingRestored)) {
                if (activation.jobId() == 0) continue;
                Job job = queueDriver.queue().job(activation.jobId()).orElse(null);
                if (job == null || !stillAuthorized(job)) {
                    pendingRestored.remove(activation);
                    if (job != null) mutations.cancelJob(activation.jobId(), REVOKED);
                }
            }
            if (activeTask() == null) startNextOrDefault();
        });
    }

    /** The current activation and every parked one, for a check that must cover all work holding the body or not. */
    private java.util.List<ActiveTask> revalidatedTasks() {
        java.util.List<ActiveTask> tasks = new java.util.ArrayList<>();
        if (activeTask() != null) tasks.add(activeTask());
        for (ActiveTaskController.Parked entry : activeTasks.allParked()) tasks.add(entry.task());
        return tasks;
    }

    /**
     * Whether a queued job's principal may still start or continue it, asked through the same factory the activation
     * boundary uses: the answer comes from the live trust book, never from the grant saved with the job.
     */
    private boolean stillAuthorized(Job job) {
        StepFactory factory = queueDriver.factory(job.id());
        // No factory means no step of this shape can be built at all; the activation boundary reports that itself.
        if (factory == null) return true;
        TaskContext context = new TaskContext(
                companion,
                (ServerLevel) companion.level(),
                this,
                actionContext(job.principal(), job.creativeSensitive()),
                settingsSupplier.get());
        try {
            if (isStructuredPlan(job.planId())) {
                PlanStepFactory planFactory = queueDriver.planFactory(job.planId(), job.tool());
                return planFactory != null && planFactory.authorized(context, step(job));
            }
            return factory.authorized(context);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    /**
     * The one resume path after a task settles: a parked activation, then a saved activation still waiting for the
     * body, then ready queued work, and only then the follow. A saved activation goes before the follow, because the
     * follow would hold the body for a second it does not need and the saved work would wait behind it every tick.
     */
    void startNextOrDefault() {
        if (activeTask() != null) return;
        if (frozenTask() != null) {
            resumeFrozen();
            return;
        }
        if (!startNextQueued()) {
            if (hasPendingRestored()) {
                startPendingRestoredTask();
                if (activeTask() != null) return;
            }
            startDefault();
        }
    }

    Task combineCleanup(Task first, Task second) {
        if (first == null) return second;
        if (second == null) return first;
        return new SequenceTask(
                "scaffold cleanup",
                List.of(
                        new PlanEntry("scaffold_cleanup", ctx -> first),
                        new PlanEntry("scaffold_cleanup", ctx -> second)),
                () -> timeoutSec.getAsInt() * 20);
    }

    private boolean tryIdleRepair() {
        if (repairFactory == null) return false;
        idleRepairAttempts++;
        var queue = queueDriver.queue();
        var jobs = queue.jobs();
        java.util.Set<Long> consent = new java.util.HashSet<>();
        for (Job job : jobs) {
            if (job.planId() > 0) {
                queue.plan(job.planId()).filter(plan -> plan.autoRepair()).ifPresent(plan -> consent.add(plan.id()));
            }
        }
        // Consent is permission to try a remedy within the requester's existing authority: a plan owned by a player
        // who may no longer use the repair tool gets no gathering work started on their behalf, and its blocked step
        // is skipped rather than hiding an eligible one further down the queue.
        java.util.Map<Long, Optional<RepairPlan>> admitted = new java.util.HashMap<>();
        var selected = IdleRepairPolicy.select(
                queue,
                facts(),
                java.util.Set.of(IdleRepairPolicy.REMEDY_TOOL),
                consent,
                REPAIR_TOOLS,
                repair -> repair.prerequisite() instanceof dev.friendai.execution.queue.PlanRepair.Item candidate
                        && admitted.computeIfAbsent(
                                        repair.blocked().id(),
                                        ignored -> Optional.ofNullable(admit(repair.blocked(), argsFor(candidate))))
                                .isPresent());
        if (selected.isEmpty()) return false;
        var repair = selected.get();
        if (!(repair.prerequisite() instanceof PlanRepair.Item item)) return false;
        Job blocked = repair.blocked();
        return insertRepair(blocked, item, admitted.get(blocked.id()).orElseThrow(), false, FailurePolicy.ASK);
    }

    private Set<Long> plansAtLastDeath = Set.of();
    private Set<String> deliveryItemsLostAtLastDeath = Set.of();

    /** In-memory evidence only. A loaded queue alone cannot authorize a death-stock acquisition. */
    public record DeliveryDeathCarry(Set<Long> plans, Set<String> lostItems, Set<Long> attempts) {}

    private long attemptedDeliveryDropRecovery = -1;

    @Override
    public boolean mayRecoverDropsAutonomously(long deathTick) {
        // Once a delivery has taken this trip, the idle reflex must not walk it behind a pause or cancellation.
        return attemptedDeliveryDropRecovery != deathTick;
    }

    private enum StockActivation {
        READY,
        RECOVERING,
        QUEUE_CHANGED,
        WAITING
    }

    private StockActivation repairMissingQueuedStock(Job job, Task task, TaskContext context) {
        var queue = queueDriver.queue();
        if (job.planId() == 0 || !plansAtLastDeath.contains(job.planId())) return StockActivation.READY;
        var stock = task.missingQueuedStock(context).orElse(null);
        if (stock == null || !deliveryItemsLostAtLastDeath.contains(stock.item().item())) return StockActivation.READY;
        var missing = stock.item();
        var matcher = ItemMatcher.parse(missing.item()).orElseThrow();
        var recovery = RecoverDropsTask.forDelivery(context, matcher, attemptedDeliveryDropRecovery);
        if (recovery.isPresent()) {
            queueDriver.markRunning(job.id());
            queueDriver.removeAwaitingDecision(job.planId());
            // Use the delivery's existing slot and authority so holds, deadlines and cancellations cover the trip.
            try {
                startQueuedTask(job, recovery.get(), context, "activation", 0, 0);
                queueDriver.resetBlockedClock();
                return StockActivation.RECOVERING;
            } catch (RuntimeException failure) {
                LOGGER.warn("Death drop recovery could not start for delivery job {}", job.id(), failure);
                queueDriver.requeue(job.id());
                return StockActivation.QUEUE_CHANGED;
            }
        }
        if (queue.plan(job.planId()).filter(PlanRecord::autoRepair).isEmpty()) return StockActivation.READY;

        // Wait through this dispatch without altering the existing job's pause, identity or failure policy.
        if (queue.jobs().stream()
                .anyMatch(other -> !JobQueue.terminal(other)
                        && QueuePolicy.dependenciesDone(queue, other)
                        && IdleRepairPolicy.acquires(other, missing.item()))) {
            return StockActivation.WAITING;
        }
        RepairPlan admitted = missing.count() <= ObtainTools.MAX_ITEM_COUNT ? admit(job, argsFor(missing)) : null;
        if (admitted != null
                && insertRepair(
                        job, missing, admitted, true, stock.allowPartial() ? FailurePolicy.SKIP : FailurePolicy.ASK)) {
            return StockActivation.QUEUE_CHANGED;
        }
        if (stock.allowPartial()) return StockActivation.READY;

        String reason = "You (the companion) could not replace the " + missing.item() + " needed for strict delivery";
        queue.failForDecision(job.id(), reason);
        refuseActivation(job, reason, TaskDisposition.FAILED);
        queueDriver.markAwaitingDecision(job.planId());
        queueDriver.reportWaiting(job.planId(), job.id(), reason);
        return StockActivation.QUEUE_CHANGED;
    }

    private boolean insertRepair(
            Job blocked, PlanRepair.Item item, RepairPlan plan, boolean stock, FailurePolicy onFailure) {
        var queue = queueDriver.queue();
        // The delivery job gets one attempt even if its item arguments are edited before it starts again.
        var key = new RepairRequest(blocked.id(), stock ? "" : item.item(), stock);
        if (repairRequests.size() >= MAX_TRACKED_REPAIRS) pruneRepairRequests(facts());
        if (!repairRequests.add(key)) return false;
        var step = new dev.friendai.execution.queue.QueuedStep(
                dev.friendai.execution.queue.IdleRepairPolicy.REMEDY_TOOL,
                argsFor(item),
                blocked.priority(),
                java.util.List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                onFailure,
                1,
                java.util.List.of(),
                blocked.principal(),
                plan.creativeSensitive());
        var result = queue.insertPrerequisite(blocked.id(), step);
        if (!result.ok()) {
            // No room is not a failure of the blocked step: the remedy is forgotten and retried once a row or the
            // argument budget frees up, and the blocked step stays visible to the blocked notice meanwhile.
            repairRequests.remove(key);
            queueDriver.deferNextPoll(POLL_INTERVAL_TICKS);
            return false;
        }
        long id = queue.jobs().stream().mapToLong(Job::id).max().orElse(-1);
        if (id < 0) {
            repairRequests.remove(key);
            return false;
        }
        queueDriver.addFactory(id, plan.factory());
        repairs.put(id, false);
        if (repairs.size() > MAX_TRACKED_REPAIRS) {
            var oldest = repairs.keySet().iterator();
            if (oldest.hasNext()) {
                oldest.next();
                oldest.remove();
            }
        }
        idleRepairInserted++;
        return true;
    }

    private static JsonObject argsFor(dev.friendai.execution.queue.PlanRepair.Item item) {
        JsonObject args = new JsonObject();
        args.addProperty("item", item.item());
        args.addProperty("count", item.count());
        return args;
    }

    /**
     * Builds the remedy through the registered tool admission and the activation gates a queued step passes, or
     * returns null when the requester may no longer run it.
     */
    private RepairPlan admit(Job blocked, JsonObject args) {
        if (repairFactory == null) return null;
        var admitted = repairFactory.forCaller(blocked.principal(), args.deepCopy());
        if (admitted.isEmpty()) return null;
        RepairPlan plan = admitted.get();
        // The same gates a step the owner queued passes: current access, then the creative grant it declares.
        CreativeActionContext actionContext = actionContext(blocked.principal(), plan.creativeSensitive());
        if (!plan.factory().authorized(queueTaskContext(actionContext))) return null;
        try {
            requireCreativeAuthorization(blocked.principal(), plan.creativeSensitive());
        } catch (RuntimeException refused) {
            return null;
        }
        return plan;
    }

    /** Copies the live delivery attempts and correlates the loss with plans already queued at death. */
    public DeliveryDeathCarry captureDeliveryDeathCarry(Set<String> lostItems) {
        var queue = queueDriver.queue();
        Set<Long> plans =
                queue.plans().stream().map(PlanRecord::id).collect(java.util.stream.Collectors.toUnmodifiableSet());
        Set<Long> attempts = repairRequests.stream()
                .filter(RepairRequest::stock)
                .map(RepairRequest::jobId)
                .filter(id ->
                        queue.job(id).filter(job -> !JobQueue.terminal(job)).isPresent())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return new DeliveryDeathCarry(plans, lostItems, attempts);
    }

    /** Restores the in-memory evidence before the carried queue is installed on the replacement body. */
    public void restoreDeliveryDeathCarry(DeliveryDeathCarry evidence) {
        plansAtLastDeath = evidence.plans();
        deliveryItemsLostAtLastDeath = evidence.lostItems();
        attemptedDeliveryDropRecovery = -1;
        evidence.attempts().forEach(id -> repairRequests.add(new RepairRequest(id, "", true)));
    }

    /** The once-per-blocked-fact memory is bounded; a stale entry is dropped when its step moved on. */
    private void pruneRepairRequests(GuardFacts facts) {
        repairRequests.removeIf(key -> {
            Job blocked = queueDriver.queue().job(key.jobId()).orElse(null);
            if (blocked == null || JobQueue.terminal(blocked)) return true;
            return !key.stock() && (blocked.state() != JobState.PENDING || !stillNeeds(blocked, key.item(), facts));
        });
    }

    /**
     * Keeps a remedy tied to the step that needs it. When that step is gone or settled the remedy is cancelled through
     * the ordinary job path, so a running task stops at its own boundary. When the owner holds the step, the same hold
     * is mirrored onto the remedy: the gathering work freezes at the boundary a hand-queued step would and resumes on
     * release, instead of carrying on for a plan the owner paused.
     */
    private void reconcileRepairs() {
        // The link is read from the queue itself, so a queue restored from a save keeps it even though only the
        // holds were persisted; the engine derives the same pairs the live tracking holds.
        java.util.List<dev.friendai.execution.queue.AutomaticRepairs.Repair> live =
                dev.friendai.execution.queue.AutomaticRepairs.of(queueDriver.queue());
        if (live.isEmpty() && repairs.isEmpty()) return;
        GuardFacts facts = null;
        java.util.List<Long> cancel = new java.util.ArrayList<>();
        java.util.List<String> reasons = new java.util.ArrayList<>();
        java.util.Set<Long> derived = new java.util.HashSet<>();
        for (var repair : live) derived.add(repair.remedy());
        // A remedy the live tracking knows but the queue no longer links to its step is settled with it, exactly as
        // a live step going away does; a remedy only the restored queue names is adopted by the tracking below.
        var tracked = repairs.keySet().iterator();
        while (tracked.hasNext()) {
            long remedyId = tracked.next();
            Job remedy = queueDriver.queue().job(remedyId).orElse(null);
            if (remedy == null || JobQueue.terminal(remedy)) {
                tracked.remove();
                continue;
            }
            if (!derived.contains(remedyId)) {
                cancel.add(remedyId);
                reasons.add("the step it was fetching for is no longer waiting");
                tracked.remove();
            }
        }
        for (var repair : live) {
            long remedyId = repair.remedy();
            Job remedy = queueDriver.queue().job(remedyId).orElse(null);
            if (remedy == null || JobQueue.terminal(remedy)) {
                repairs.remove(remedyId);
                continue;
            }
            Job blocked = queueDriver.queue().job(repair.blocked()).orElse(null);
            if (blocked == null || blocked.state() != JobState.PENDING) {
                cancel.add(remedyId);
                reasons.add("the step it was fetching for is no longer waiting");
                repairs.remove(remedyId);
                forgetRepairRequests(repair.blocked());
                continue;
            }
            boolean inherited = Boolean.TRUE.equals(repairs.getOrDefault(remedyId, false));
            if (facts == null) facts = facts();
            QueueHold hold = QueuePolicy.blockingHold(queueDriver.queue(), blocked, facts)
                    .orElse(null);
            if (hold != null
                    && !hold.equals(
                            queueDriver.queue().hold(HoldKey.job(remedyId)).orElse(null))) {
                try {
                    queueDriver.queue().setHold(HoldKey.job(remedyId), hold);
                    repairs.put(remedyId, true);
                } catch (IllegalArgumentException tooManyHolds) {
                    // The hold table is full: stop the remedy rather than let it run for held work.
                    cancel.add(remedyId);
                    reasons.add("the step it was fetching for is held");
                    repairs.remove(remedyId);
                    forgetRepairRequests(repair.blocked());
                }
            } else if (hold == null && inherited) {
                queueDriver.queue().release(HoldKey.job(remedyId));
                repairs.put(remedyId, false);
            }
        }
        for (int i = 0; i < cancel.size(); i++) cancelJob(cancel.get(i), reasons.get(i));
    }

    /** Drops the once-per-fact markers of a step whose remedy was cancelled, so a later repair may be tried again. */
    private void forgetRepairRequests(long blocked) {
        repairRequests.removeIf(key -> key.jobId() == blocked && !key.stock());
    }

    /** Whether this job still has the guard a remedy for {@code item} would satisfy. */
    private static boolean stillNeeds(Job job, String item, GuardFacts facts) {
        for (var guard : job.guards()) {
            if (guard instanceof dev.friendai.execution.queue.Guard.HasItem has && item.equals(has.item()))
                return has.evaluate(facts) == dev.friendai.execution.queue.Guard.Truth.FALSE;
            if (guard instanceof dev.friendai.execution.queue.Guard.ToolAtLeast tool
                    && item.equals(REPAIR_TOOLS.itemFor(tool.block()).orElse(null)))
                return tool.evaluate(facts) == dev.friendai.execution.queue.Guard.Truth.FALSE;
        }
        return false;
    }

    void startDefault() {
        if (!paused
                && !held()
                && !suspended
                && activeTask() == null
                && !hasPendingRestored()
                && !plansAwaitingDecision()
                && defaultFollow.getAsBoolean()
                && mayFollowOwner.getAsBoolean()) {
            ServerSettings settings = settingsSupplier.get();
            try {
                activeTasks.start(
                        new FollowTask(true),
                        new TaskStartContext(
                                "follow",
                                null,
                                null,
                                false,
                                true,
                                false,
                                0,
                                0,
                                0,
                                false,
                                settings,
                                baseContext(),
                                LogContext.NONE,
                                ORIGIN_AUTONOMY));
            } catch (RuntimeException e) {
                LOGGER.warn("Default follow failed to start", e);
            }
        }
    }
    /**
     * A plan whose remaining steps wait for a decision is not idleness: the companion stands where it is and the
     * failure is reported from there, so the follow cannot preempt the work it is about.
     */
    private boolean plansAwaitingDecision() {
        return queueDriver.isAwaitingDecision();
    }

    public long persistenceActiveJobId() {
        // A task waiting for its owner to log in is still the active work of its job: a save must keep the document
        // consistent (the RUNNING job with its active id) or the whole queue would be discarded.
        if (!pendingRestored.isEmpty() && pendingRestored.getFirst().jobId() > 0) {
            return pendingRestored.getFirst().jobId();
        }
        return activeTask() != null && activeTask().jobId() > 0
                ? activeTask().jobId()
                : frozenTask() == null ? 0 : frozenTask().jobId();
    }

    /**
     * The active ticks the activation named by {@link #persistenceTaskState()} has already spent. A save is a position
     * in the task's budget, so its remaining time depends on this number rather than on a fresh activation clock.
     */
    public int persistenceActiveElapsedTicks() {
        if (!pendingRestored.isEmpty()) return pendingRestored.getFirst().elapsedTicks();
        return activeTasks.elapsedActiveTicks();
    }

    /** The timeout the activation named by {@link #persistenceTaskState()} runs under, so a reload keeps its contract. */
    public int persistenceActiveTimeoutSec() {
        if (!pendingRestored.isEmpty()) return pendingRestored.getFirst().timeoutSec();
        return activeTasks.activeTimeoutSec();
    }

    public Optional<TaskState> persistenceTaskState() {
        if (!pendingRestored.isEmpty()) {
            return persistenceState(pendingRestored.getFirst().task(), "pending restored task");
        }
        ActiveTask active = activeTask() != null && activeTask().jobId() > 0
                ? activeTask()
                : frozenTask() != null ? frozenTask() : activeTask();
        if (active == null || active.defaultActivity() || active.task().type().equals("follow"))
            return Optional.empty();
        return persistenceState(active.task(), "task " + active.toolName());
    }

    /**
     * Every activation a save must carry, one per RUNNING job: the active one, every parked one and every restored one
     * still waiting for its owner or for the body. A follow is not world work and a stand-alone restored activation
     * has no job row, so neither is named here; a job the save cannot checkpoint is re-queued by
     * {@link #settleUnclaimedRunningRows()} rather than left RUNNING without an activation. This is what lets a reload
     * bring back each held job with its own checkpoint and budget instead of only the last one.
     */
    public java.util.List<PersistedActivation> persistenceActivations() {
        java.util.List<PersistedActivation> saved = new java.util.ArrayList<>();
        for (RestoredActivation activation : pendingRestored) {
            if (activation.jobId() <= 0) continue;
            persistenceState(activation.task(), "pending restored task")
                    .ifPresent(state -> saved.add(new PersistedActivation(
                            activation.jobId(), state, activation.elapsedTicks(), activation.timeoutSec())));
        }
        ActiveTask current = activeTask();
        if (current != null && current.jobId() > 0 && !current.defaultActivity()) {
            persistenceState(current.task(), "task " + current.toolName())
                    .ifPresent(state -> saved.add(new PersistedActivation(
                            current.jobId(), state, activeTasks.elapsedActiveTicks(), activeTasks.activeTimeoutSec())));
        }
        for (ActiveTaskController.Parked entry : activeTasks.allParked()) {
            ActiveTask task = entry.task();
            if (task.jobId() <= 0 || task.defaultActivity()) continue;
            persistenceState(task.task(), "parked task " + task.toolName())
                    .ifPresent(state -> saved.add(
                            new PersistedActivation(task.jobId(), state, entry.elapsedTicks(), task.timeoutSec())));
        }
        // A running row left out of this list is re-queued by the restore, which is the safe answer when no
        // checkpoint describes it: a repeat of an unrecorded attempt is better than a RUNNING row that never runs.
        return saved;
    }

    /** One activation a save carries: the job it belongs to, its checkpoint, the active work it spent and its timeout. */
    public record PersistedActivation(long jobId, TaskState state, int elapsedTicks, int timeoutSec) {}

    private Optional<TaskState> persistenceState(Task task, String label) {
        String data;
        try {
            data = task.saveData();
        } catch (RuntimeException error) {
            LOGGER.warn("{} failed to save its checkpoint", label, error);
            return Optional.empty();
        }
        if (data == null) return Optional.empty();
        try {
            return Optional.of(new TaskState(task.type(), data));
        } catch (IllegalArgumentException oversized) {
            LOGGER.warn("{} checkpoint exceeds the save limit", label);
            return Optional.empty();
        }
    }
    /** Installs validated state; decoding, authorization and recovery policy belong to TaskPersistenceCoordinator. */
    public void installRestoredState(
            QueueSave.Decoded decoded,
            Map<Long, StepFactory> restoredFactories,
            Map<Long, Map<String, PlanStepFactory>> restoredPlanFactories,
            Task restoredTask) {
        installRestoredState(decoded, restoredFactories, restoredPlanFactories, restoredTask, Map.of(), 0, 0);
    }

    /** The same install with the progress saved for jobs that had failed and may run again. */
    public void installRestoredState(
            QueueSave.Decoded decoded,
            Map<Long, StepFactory> restoredFactories,
            Map<Long, Map<String, PlanStepFactory>> restoredPlanFactories,
            Task restoredTask,
            Map<Long, RetryCheckpoints.Entry> retryProgress) {
        installRestoredState(decoded, restoredFactories, restoredPlanFactories, restoredTask, retryProgress, 0, 0);
    }

    public void installRestoredState(
            QueueSave.Decoded decoded,
            Map<Long, StepFactory> restoredFactories,
            Map<Long, Map<String, PlanStepFactory>> restoredPlanFactories,
            Task restoredTask,
            Map<Long, RetryCheckpoints.Entry> retryProgress,
            int elapsedActiveTicks) {
        installRestoredState(
                decoded, restoredFactories, restoredPlanFactories, restoredTask, retryProgress, elapsedActiveTicks, 0);
    }

    /** The same install with the active budget and timeout the restored activation keeps from before the save. */
    public void installRestoredState(
            QueueSave.Decoded decoded,
            Map<Long, StepFactory> restoredFactories,
            Map<Long, Map<String, PlanStepFactory>> restoredPlanFactories,
            Task restoredTask,
            Map<Long, RetryCheckpoints.Entry> retryProgress,
            int elapsedActiveTicks,
            int timeoutSec) {
        inTransition(() -> installRestoredStateActive(
                decoded,
                restoredFactories,
                restoredPlanFactories,
                restoredTask,
                retryProgress,
                elapsedActiveTicks,
                timeoutSec));
    }

    private void installRestoredStateActive(
            QueueSave.Decoded decoded,
            Map<Long, StepFactory> restoredFactories,
            Map<Long, Map<String, PlanStepFactory>> restoredPlanFactories,
            Task restoredTask,
            Map<Long, RetryCheckpoints.Entry> retryProgress,
            int elapsedActiveTicks,
            int timeoutSec) {
        syncSettings();
        retryCheckpoints.restore(retryProgress);
        pendingRestored.clear();
        queueDriver.restore(decoded, restoredFactories, restoredPlanFactories);
        activeTasks.reset();
        installRestoredActivation(restoredTask, decoded.activeJobId(), elapsedActiveTicks, timeoutSec);
        queueDriver.rebuildAwaitingDecisionState();
        registerRepairs();
        // The first reconcile runs now, before any poll can start the loaded rows: a remedy whose saved hold came from
        // its step is released if that step is no longer held, and a hold the save lost is restored.
        reconcileRepairs();
    }

    /**
     * Settles the saved RUNNING rows no activation was installed for. Called after every saved activation is in place
     * — a save from a body that could keep several carries several, and each keeps its own job — so a row that is
     * still bare is work whose checkpoint the save did not carry, and it is re-queued rather than left RUNNING forever
     * (a RUNNING row without a task would never start again, and its job would read as active work that is not).
     */
    public void settleUnclaimedRunningRows() {
        inTransition(() -> {
            for (Job job : List.copyOf(queueDriver.queue().jobs()))
                if (job.state() == JobState.RUNNING && !ownsActivation(job.id())) queueDriver.requeue(job.id());
        });
    }

    /** Whether a saved activation — running, parked, or waiting for its owner — already belongs to this job. */
    private boolean ownsActivation(long jobId) {
        if (jobId <= 0) return false;
        if (activeTask() != null && activeTask().jobId() == jobId) return true;
        if (activeTasks.parkedFor(jobId) != null) return true;
        for (RestoredActivation activation : pendingRestored) if (activation.jobId() == jobId) return true;
        return false;
    }

    /**
     * Installs one restored activation: starts it now when the runner may run, otherwise keeps it in the pending list
     * so a join or a release starts it with the budget the save carried. A task with no job is a stand-alone restore
     * that the coordinator started directly before the save.
     */
    private void installRestoredActivation(
            Task restoredTask, long activeJobId, int elapsedActiveTicks, int timeoutSec) {
        if (restoredTask == null) return;
        Job activeJob =
                activeJobId == 0 ? null : queueDriver.queue().job(activeJobId).orElse(null);
        if (activeJob != null && activeJob.state() == JobState.RUNNING) {
            claimDeliveryRecovery(restoredTask);
            if (suspended) {
                pendingRestored.add(
                        new RestoredActivation(restoredTask, activeJob.id(), elapsedActiveTicks, timeoutSec));
            } else {
                startRestoredTask(restoredTask, activeJob, elapsedActiveTicks, timeoutSec);
            }
        } else if (activeJob == null) {
            if (suspended) {
                pendingRestored.add(new RestoredActivation(restoredTask, 0, elapsedActiveTicks, timeoutSec));
            } else {
                restore(restoredTask, elapsedActiveTicks, timeoutSec);
            }
        }
    }

    /**
     * Installs the activations a save carried beyond the one named by {@code decoded.activeJobId()}: each belongs to
     * its own RUNNING job. They are started one at a time — the body is one — so the rest wait here for their turn.
     */
    public void installAdditionalActivations(
            List<RestoredActivation> activations, Map<Long, StepFactory> restoredFactories) {
        inTransition(() -> {
            for (RestoredActivation activation : activations) {
                Job job = queueDriver.queue().job(activation.jobId()).orElse(null);
                if (job == null || job.state() != JobState.RUNNING) continue;
                claimDeliveryRecovery(activation.task());
                StepFactory factory = restoredFactories.get(job.id());
                if (factory != null) queueDriver.addFactory(job.id(), factory);
                if (suspended || activeTask() != null) {
                    pendingRestored.add(activation);
                } else {
                    startRestoredTask(activation.task(), job, activation.elapsedTicks(), activation.timeoutSec());
                }
            }
        });
    }

    /**
     * Re-derives which live jobs are automatic remedies. A saved queue records the remedy and its blocked step as an
     * ordinary dependency, so the link survives the reload without a second saved structure; the inherited-hold flag
     * is inferred from the saved holds, because both rows carrying the same hold is what only the mirror produces. The
     * execution save rebuilds the queue in a fresh coordinator, so its restore calls this.
     */
    public void registerRepairs() {
        repairs.clear();
        JobQueue queue = queueDriver.queue();
        for (var repair : dev.friendai.execution.queue.AutomaticRepairs.of(queue)) {
            QueueHold onRemedy = queue.hold(HoldKey.job(repair.remedy())).orElse(null);
            QueueHold onStep = queue.hold(HoldKey.job(repair.blocked())).orElse(null);
            repairs.put(repair.remedy(), onRemedy != null && onRemedy.equals(onStep));
        }
    }

    private void startRestoredTask(Task restoredTask, Job activeJob) {
        startRestoredTask(restoredTask, activeJob, 0, 0);
    }

    private void startRestoredTask(Task restoredTask, Job activeJob, int elapsedActiveTicks, int timeoutSec) {
        // A save names the principal, not the access: a grant withdrawn while the checkpoint waited must not resume.
        if (!stillAuthorized(activeJob)) {
            mutations.cancelJob(activeJob.id(), REVOKED);
            return;
        }
        CreativeActionContext actionContext = actionContext(activeJob.principal(), activeJob.creativeSensitive());
        try {
            TaskContext context = new TaskContext(
                    companion, (ServerLevel) companion.level(), this, actionContext, settingsSupplier.get());
            startQueuedTask(activeJob, restoredTask, context, ORIGIN_RESTORE, elapsedActiveTicks, timeoutSec);
        } catch (RuntimeException e) {
            if (isDeliveryRecovery(restoredTask)) {
                LOGGER.warn("Death drop recovery could not resume for delivery job {}", activeJob.id(), e);
                queueDriver.requeue(activeJob.id());
            } else queueDriver.fail(activeJob.id(), activeTasks.crashSummary(e));
        }
    }

    TaskContext context() {
        ActiveTask active = activeTask() != null ? activeTask() : frozenTask();
        ServerSettings settings = active == null ? settingsSupplier.get() : active.settings();
        CreativeActionContext actionContext = active == null ? null : active.creativeActionContext();
        return context(settings, actionContext);
    }

    TaskContext context(ActiveTask active) {
        return context(active.settings(), active.creativeActionContext(), active.logContext());
    }

    private TaskContext baseContext() {
        return context(settingsSupplier.get(), null);
    }

    ActiveTask activeTask() {
        return activeTasks.currentActive();
    }

    /** The task this runner is executing, for tests and diagnostics that inspect its checkpoint. */
    public Task persistenceTask() {
        ActiveTask active = activeTask();
        return active == null ? null : active.task();
    }

    ActiveTask frozenTask() {
        return activeTasks.frozenActive();
    }

    /** Every activation that gave up the body and waits for its own job, oldest first. */
    java.util.List<ActiveTaskController.Parked> parkedTasks() {
        return activeTasks.allParked();
    }

    /** The parked activation of one job, or null. */
    ActiveTaskController.Parked parkedTaskOf(long jobId) {
        return activeTasks.parkedFor(jobId);
    }

    void stopFrozen(String reason) {
        for (ActiveTaskController.Parked entry : activeTasks.allParked()) {
            activeTasks.stopFrozen(entry.task().jobId(), new StopRequest(reason), context(entry.task()));
        }
    }

    /** Stops one parked activation by its job, leaving every other parked activation in place. */
    void stopFrozen(long jobId, String reason) {
        ActiveTaskController.Parked entry = activeTasks.parkedFor(jobId);
        if (entry != null) activeTasks.stopFrozen(jobId, new StopRequest(reason), context(entry.task()));
    }

    void emit(java.util.function.Consumer<TaskEventSink> event) {
        events.emit(event);
    }

    <T> T inTransition(java.util.function.Supplier<T> action) {
        return events.inTransition(action);
    }

    void inTransition(Runnable action) {
        events.inTransition(action);
    }

    private TaskContext context(ServerSettings settings, CreativeActionContext actionContext) {
        return context(settings, actionContext, LogContext.NONE);
    }

    private TaskContext context(ServerSettings settings, CreativeActionContext actionContext, LogContext logContext) {
        return new TaskContext(
                companion,
                (ServerLevel) companion.level(),
                this,
                actionContext,
                settings,
                logContext,
                structureBuilder);
    }

    private CreativeActionContext actionContext(Caller caller, boolean creativeSensitive) {
        return caller == null || caller.uuid() == null || !creativeSensitive
                ? null
                : new CreativeActionContext(caller.uuid(), companion.creativeModeRevision());
    }

    CreativeActionContext actionContext(java.util.UUID principal, boolean creativeSensitive) {
        return principal == null || !creativeSensitive
                ? null
                : new CreativeActionContext(principal, companion.creativeModeRevision());
    }
    /** Reconstructs only the authority that the saved principal proves; unknown actors stay guests. */
    private Caller callerFor(java.util.UUID principal) {
        if (principal == null) return null;
        AccessLevel access = principal.equals(companion.ownerUuid()) ? AccessLevel.OWNER : AccessLevel.GUEST;
        return new Caller(principal, "", access);
    }

    void requireCreativeAuthorization(java.util.UUID principal, boolean creativeSensitive) {
        if (!companion.creativeMode() || !creativeSensitive) return;
        CreativeActionContext context = actionContext(principal, true);
        if (!CreativeModeService.isActionAuthorized(companion, context, CreativeAction.WORLD_CHANGING_TASK)) {
            throw new IllegalArgumentException(
                    "creative mode requires its online operator owner for world-changing tasks");
        }
    }
}
