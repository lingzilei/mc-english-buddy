package dev.friendai.server.execution;

import dev.friendai.agent.autonomy.AutonomousWork;
import dev.friendai.agent.plan.PlannerScope;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.GuardFacts;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.PlanCursor;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanInterpreter;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.PlanRecord;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.queue.QueuePolicy;
import dev.friendai.execution.queue.QueueSave;
import dev.friendai.execution.queue.QueueText;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.features.creative.CreativeActionContext;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.task.TaskContext;
import dev.friendai.task.plan.PlanStepFactory;
import dev.friendai.task.plan.StepFactory;
import dev.friendai.task.queue.CompanionGuardFacts;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Owns queued jobs, plan progression, guard results and task factories for one execution coordinator. */
public final class QueueDriver {
    private final ExecutionCoordinator coordinator;
    private JobQueue queue;
    private ServerSettings queueSettings = ServerSettings.DEFAULTS;
    private final Map<Long, StepFactory> factories = new HashMap<>();
    private final Map<Long, Map<String, PlanStepFactory>> structuredFactories = new HashMap<>();

    private record BlockReport(long jobId, String reason, long since, boolean decision, boolean reminded) {
        boolean matches(long job, String cause, boolean needsDecision) {
            return jobId == job && reason.equals(cause) && decision == needsDecision;
        }
    }

    private final Map<Long, BlockReport> blockedPlans = new HashMap<>();
    private final Set<Long> awaitingDecision = new HashSet<>();
    private final Set<Long> autonomousPlans = new HashSet<>();
    private long blockedSince = -1;
    private long nextPoll;
    private CompanionGuardFacts sharedFacts;
    private long pendingTravelled = -1;

    QueueDriver(ExecutionCoordinator coordinator) {
        this.coordinator = coordinator;
        this.queue = new JobQueue(queueSettings.queueLimits());
    }

    JobQueue queue() {
        return queue;
    }

    void advanceClock() {
        queue.advanceClock();
    }

    void markRunning(long id) {
        queue.markRunning(id);
        blockedPlans.remove(queue.job(id).orElseThrow().planId());
    }

    JobQueue.FailureOutcome fail(long id, String reason) {
        return queue.fail(id, reason);
    }

    JobQueue.FailureOutcome failPermanently(long id, String reason) {
        return queue.failPermanently(id, reason);
    }

    void finish(long id, String summary) {
        queue.finish(id, summary);
    }

    void remove(long id) {
        queue.remove(id);
        // A row kept as another step's blocker can be retried, so its factory outlives the settlement.
        if (queue.job(id).isEmpty()) factories.remove(id);
    }

    void cancelJob(long id) {
        queue.cancel(id);
    }

    void cancelJob(long id, String reason) {
        queue.cancel(id, reason);
    }

    void cancelPlan(long id) {
        queue.cancelPlan(id);
    }

    void requeue(long id) {
        queue.requeue(id);
    }

    List<Long> expiredPlans() {
        return queue.expiredPlans();
    }

    void markAwaitingDecision(long id) {
        awaitingDecision.add(id);
    }

    void clearAwaitingDecision(long id) {
        awaitingDecision.remove(id);
    }

    void clearBlockedPlan(long id) {
        blockedPlans.remove(id);
    }

    void resetBlockedClock() {
        blockedSince = -1;
    }

    void deferNextPoll(long interval) {
        nextPoll = queue.clock() + interval;
    }

    boolean pollDue() {
        return queue.clock() >= nextPoll;
    }

    boolean isAutonomous(long planId) {
        return autonomousPlans.contains(planId);
    }

    /**
     * True for a plan free time queued itself. The mark is in memory and is dropped by a restart, while the plan's goal
     * prefix is saved with the queue, so the saved marker is honoured whenever the mark is missing.
     */
    boolean autonomousPlan(long planId) {
        if (autonomousPlans.contains(planId)) return true;
        return planId > 0
                && queue.plan(planId)
                        .map(plan -> plan.goal().startsWith(AutonomousWork.PLAN_PREFIX))
                        .orElse(false);
    }

    /**
     * Whether one job's tool may start now. A job of an autonomous plan must not build while
     * {@code autonomy.allowBuilding} is off, and the answer is read at the step, so a setting switched while the plan
     * waited is honoured. A job the owner queued keeps every tool.
     *
     * @param placesBlocks whether the tool raises, places or clears construction
     */
    boolean autonomyAllows(long planId, String tool, boolean placesBlocks) {
        if (!placesBlocks) return true;
        return AutonomousWork.mayStart(
                autonomousPlan(planId), coordinator.settings().autonomy().allowBuilding(), true);
    }

    /**
     * Whether a tool raises, places or clears construction. The activation boundary asks this rather than the markup a
     * factory could ignore, so a tool the runtime never registered is still refused when its name is a building one.
     */
    private boolean builds(String tool) {
        if (coordinator.markedBuildingTools().contains(tool)) return true;
        return PlannerScope.builds(tool, coordinator.buildToolGroups().get(tool));
    }

    long totalTravelledDistance() {
        return sharedFacts == null ? 0 : sharedFacts.totalTravelledDistance();
    }

    GuardFacts refreshFacts(CompanionEntity companion) {
        if (sharedFacts == null) sharedFacts = new CompanionGuardFacts(companion);
        sharedFacts.refresh();
        applyPendingTravelled();
        return sharedFacts;
    }

    GuardFacts refreshPlanFacts(CompanionEntity companion, PlanRecord plan) {
        if (sharedFacts == null) sharedFacts = new CompanionGuardFacts(companion);
        // A flat plan has no saved cursor, so its facts expose the time since it was added and no distance baseline
        // rather than pretending the queue's own start is the plan's.
        sharedFacts.refresh(
                plan.cursor() == null ? plan.addedTick() : plan.cursor().startTick(),
                plan.cursor() == null ? -1 : plan.cursor().startDistance());
        applyPendingTravelled();
        return sharedFacts;
    }

    private void applyPendingTravelled() {
        if (pendingTravelled >= 0 && sharedFacts != null) {
            sharedFacts.restoreTravelled(pendingTravelled);
            pendingTravelled = -1;
        }
    }

    /** Remembers the odometer in the queue so plan baselines survive a save and reload. */
    void rememberTravelled() {
        if (sharedFacts == null) return;
        queue.travelledDistance(Math.max(queue.travelledDistance(), sharedFacts.totalTravelledDistance()));
    }

    JobQueue.Result skipJob(long id) {
        Job job = queue.job(id).orElse(null);
        if (job == null) return JobQueue.Result.error("unknown job #" + id);
        JobQueue.Result result = queue.skip(id, Job.SKIP_OWNER);
        if (!result.ok()) return result;
        if (job.planId() == 0) {
            remove(job.id());
        } else if (isStructuredPlan(job.planId())) {
            advanceStructuredPlan(job.planId(), new PlanInterpreter.ActionResult.Succeeded());
        } else if (queue.planStatus(job.planId()) == PlanStatus.DONE
                || queue.planStatus(job.planId()) == PlanStatus.FAILED) {
            finishPlan(
                    job.planId(),
                    QueueText.planSummary(queue, job.planId()),
                    queue.planStatus(job.planId()) == PlanStatus.DONE);
        }
        return result;
    }

    Job enqueue(QueuedStep step) {
        return queue.addDirect(step);
    }

    JobQueue.Added enqueuePlan(String goal, List<QueuedStep> steps, PlanOptions options) {
        return queue.addPlan(goal, steps, options);
    }

    long enqueueStructuredPlan(
            String goal, PlanDefinition definition, PlanOptions options, long startTick, long distance) {
        long id = queue.addStructuredPlan(goal, definition, options);
        queue.updatePlanCursor(id, PlanCursor.start(startTick, distance));
        return id;
    }

    JobQueue.Result clear() {
        factories.clear();
        structuredFactories.clear();
        awaitingDecision.clear();
        autonomousPlans.clear();
        blockedPlans.clear();
        resetAfterClear();
        return queue.clear();
    }

    void clearFactory(long id) {
        factories.remove(id);
    }

    void clearFactories() {
        factories.clear();
        structuredFactories.clear();
    }

    void clearPlanState() {
        blockedPlans.clear();
        awaitingDecision.clear();
    }

    void removeAwaitingDecision(long id) {
        awaitingDecision.remove(id);
    }

    void clearAwaitingDecisions() {
        awaitingDecision.clear();
    }

    void addStructuredFactories(long planId, Map<String, PlanStepFactory> planFactories) {
        structuredFactories.put(planId, Map.copyOf(planFactories));
    }

    void pruneFactories() {
        factories.keySet().removeIf(id -> queue.job(id).isEmpty());
    }

    void clearFactoryForRemovedJobs() {
        factories.keySet().removeIf(id -> queue.job(id).isEmpty());
    }

    void addFactory(long jobId, StepFactory factory) {
        factories.put(jobId, factory);
    }

    void markAutonomous(long planId) {
        autonomousPlans.add(planId);
    }

    void unmarkAutonomous(long planId) {
        autonomousPlans.remove(planId);
    }

    void resetAfterClear() {
        blockedSince = -1;
        nextPoll = 0;
    }

    boolean isAwaitingDecision() {
        awaitingDecision.removeIf(id -> queue.planStatus(id) != PlanStatus.NEEDS_DECISION);
        return !awaitingDecision.isEmpty();
    }

    void rebuildAwaitingDecisionState() {
        awaitingDecision.clear();
        for (PlanRecord plan : queue.plans())
            if (queue.planStatus(plan.id()) == PlanStatus.NEEDS_DECISION) awaitingDecision.add(plan.id());
    }

    void cancelPlanAndFinish(long id, String summary) {
        cancelPlanAndFinish(id, summary, TaskDisposition.CANCELLED);
    }

    void cancelPlanAndFinish(long id, String summary, TaskDisposition disposition) {
        List<Job> pending = queue.jobsOfPlan(id).stream()
                .filter(job -> !JobQueue.terminal(job))
                .toList();
        queue.cancelPlan(id);
        pending.forEach(job -> coordinator.publishQueuedCancellation(job, summary));
        finishPlan(id, summary, disposition);
    }

    void applySettings(ServerSettings settings) {
        if (settings == null || queueSettings == settings) return;
        queue.setLimits(settings.queueLimits());
        queueSettings = settings;
    }

    void restore(
            QueueSave.Decoded decoded,
            Map<Long, StepFactory> restoredFactories,
            Map<Long, Map<String, PlanStepFactory>> restoredPlanFactories) {
        applySettings(coordinator.settings());
        queue = decoded.queue();
        queue.setLimits(queueSettings.queueLimits());
        factories.clear();
        factories.putAll(restoredFactories);
        structuredFactories.clear();
        restoredPlanFactories.forEach((id, map) -> structuredFactories.put(id, Map.copyOf(map)));
        awaitingDecision.clear();
        blockedPlans.clear();
        nextPoll = 0;
        // The saved odometer continues where it stopped, so a plan's saved baseline still measures.
        pendingTravelled = queue.travelledDistance();
    }

    public Optional<Job> next(GuardFacts facts) {
        return QueuePolicy.next(queue, facts);
    }

    /**
     * One dispatch boundary for every kind of queued work: a ready job and a structured plan that can still emit an
     * action are compared by the same priority rule, so a conditional order is not held behind lower-priority ready
     * jobs merely because it has no materialized job yet. A plan advances only when it wins, at most one interpreter
     * step per dispatch, and its emitted action joins the ordinary ready set; if that action cannot run, the work
     * that was already ready keeps the body. An explicit interruption is not part of this comparison: a direct task
     * and an owner stop take the body at their own safe boundary.
     */
    Optional<Job> nextReady(java.util.Set<Long> waiting) {
        GuardFacts facts = coordinator.facts();
        skipUnmet(facts);
        Optional<Job> ready = QueuePolicy.next(queue, facts, waiting);
        PlanRecord plan = nextStructuredPlan().orElse(null);
        if (plan == null || (ready.isPresent() && plan.priority() <= ready.get().priority())) return ready;
        advanceStructuredPlan(plan.id(), new PlanInterpreter.ActionResult.None());
        skipUnmet(facts);
        return QueuePolicy.next(queue, facts, waiting);
    }

    public Job nextGuardSkip(GuardFacts facts) {
        for (Job job : queue.jobs()) {
            if (job.state() != dev.friendai.execution.queue.JobState.PENDING
                    || job.onUnmet() != dev.friendai.execution.queue.GuardAction.SKIP) continue;
            // A held job is neither run nor skipped: its guard is only evaluated once the owner lets it go, its
            // dependencies are done and any retry backoff has elapsed.
            if (QueuePolicy.held(queue, job, facts)
                    || !QueuePolicy.dependenciesDone(queue, job)
                    || job.retryAtTick() > queue.clock()) continue;
            if (QueuePolicy.guardConfirmedUnmet(queue, job, facts)) return job;
        }
        return null;
    }

    public PlanInterpreter.Transition advance(
            PlanDefinition definition, PlanCursor cursor, GuardFacts facts, PlanInterpreter.ActionResult result) {
        return PlanInterpreter.advance(definition, cursor, facts, result);
    }

    public StepFactory factory(long jobId) {
        return factories.get(jobId);
    }

    public PlanStepFactory planFactory(long planId, String tool) {
        return structuredFactories.getOrDefault(planId, Map.of()).get(tool);
    }

    public Optional<PlanRecord> nextStructuredPlan() {
        PlanRecord selected = null;
        boolean anyHolds = queue.hasHolds();
        GuardFacts facts = anyHolds ? coordinator.facts() : null;
        for (PlanRecord plan : queue.plans()) {
            if (plan.cursor() == null
                    || !plan.cursor().pendingActionPath().isEmpty()
                    || plan.cursor().stack().isEmpty()) continue;
            // A held structured plan emits no action; its interpreter only moves once the hold lets it.
            if (anyHolds && QueuePolicy.planHeld(queue, plan.id(), facts)) continue;
            if (selected == null
                    || plan.priority() > selected.priority()
                    || plan.priority() == selected.priority() && plan.addedTick() < selected.addedTick()) {
                selected = plan;
            }
        }
        return Optional.ofNullable(selected);
    }

    boolean isStructuredPlan(long planId) {
        return queue.plan(planId)
                .map(plan -> plan.definition() != null && plan.cursor() != null)
                .orElse(false);
    }

    void advanceStructuredPlan(long planId, PlanInterpreter.ActionResult result) {
        PlanRecord plan = queue.plan(planId).orElse(null);
        if (plan == null || plan.cursor() == null) return;
        var transition = advance(plan.definition(), plan.cursor(), coordinator.planFacts(plan), result);
        queue.updatePlanCursor(planId, transition.cursor());
        if (transition.event() instanceof PlanInterpreter.Event.EmitAction emit) {
            QueuedStep action = emit.step();
            PlanStepFactory factory = planFactory(planId, action.tool());
            if (factory == null) {
                queue.cancelPlan(planId);
                finishPlan(planId, "task factory is unavailable for " + action.tool() + " at " + emit.path(), false);
                return;
            }
            // A step re-emitted from a tree free time drafted may be a building step the switch has since withheld. The
            // interpreter only runs the action once it is emitted, so the plan ends with the refusal instead of
            // running.
            if (!autonomyAllows(planId, action.tool(), builds(action.tool()))) {
                String refusal = AutonomousWork.refusal(action.tool());
                finishPlan(planId, refusal, false);
                return;
            }
            CreativeActionContext actionContext =
                    coordinator.actionContext(action.principal(), action.creativeSensitive());
            TaskContext taskContext = coordinator.queueTaskContext(actionContext);
            if (!factory.authorized(taskContext, action)) {
                queue.cancelPlan(planId);
                finishPlan(planId, "access to " + action.tool() + " was revoked at " + emit.path(), false);
                return;
            }
            try {
                coordinator.requireCreativeAuthorization(action.principal(), action.creativeSensitive());
                QueuedStep emitted = new QueuedStep(
                        action.tool(),
                        action.args(),
                        action.priority(),
                        action.guards(),
                        action.onUnmet(),
                        action.onFailure(),
                        action.maxAttempts(),
                        List.of(),
                        action.principal(),
                        action.creativeSensitive());
                Job job = queue.addJob(planId, emitted);
                queue.updatePlanCursor(
                        planId, queue.plan(planId).orElseThrow().cursor().withPendingJob(job.id()));
                factories.put(job.id(), context -> factory.create(context, emitted));
            } catch (RuntimeException exception) {
                queue.cancelPlan(planId);
                finishPlan(planId, "could not emit action at " + emit.path() + ": " + exception.getMessage(), false);
            }
        } else if (transition.event() instanceof PlanInterpreter.Event.Complete) {
            finishPlan(planId, "conditional plan completed", true);
        } else if (transition.event() instanceof PlanInterpreter.Event.Failed failed) {
            queue.cancelPlan(planId);
            finishPlan(planId, failed.path() + ": " + failed.reason(), false);
        }
        // An Undecided event keeps the updated cursor and emits nothing: the plan waits until the fact it needs can be
        // read, and the plan row says which one.
    }

    void skipUnmet(GuardFacts facts) {
        Job job;
        while ((job = nextGuardSkip(facts)) != null) {
            queue.skip(job.id(), Job.SKIP_CONDITION);
            if (isStructuredPlan(job.planId()))
                advanceStructuredPlan(job.planId(), new PlanInterpreter.ActionResult.Succeeded());
            else if (job.planId() > 0 && queue.planStatus(job.planId()) != PlanStatus.ACTIVE)
                finishPlan(
                        job.planId(),
                        QueueText.planSummary(queue, job.planId()),
                        queue.planStatus(job.planId()) == PlanStatus.DONE);
        }
    }

    void handleStructuredActionFailure(long planId, long jobId, String reason) {
        handleStructuredActionFailure(planId, jobId, reason, TaskDisposition.FAILED, Optional.empty());
    }

    void handleStructuredActionFailure(long planId, long jobId, String reason, TaskDisposition disposition) {
        handleStructuredActionFailure(planId, jobId, reason, disposition, Optional.empty());
    }

    void handleStructuredActionFailure(
            long planId, long jobId, String reason, TaskDisposition disposition, Optional<TaskWorkResult> workResult) {
        PlanRecord plan = queue.plan(planId).orElse(null);
        if (plan == null) return;
        FailurePolicy policy = queue.job(jobId).map(Job::onFailure).orElse(plan.onFailure());
        switch (policy) {
            case SKIP -> {
                // The plan continues past this step, so its row records an omission rather than leaving a cancelled
                // action that the archive would report as unfinished work. A row its own retry policy already skipped
                // keeps the failure text it settled with.
                queue.job(jobId)
                        .filter(job -> job.state() != JobState.SKIPPED)
                        .ifPresent(job -> queue.skip(jobId, reason));
                advanceStructuredPlan(planId, new PlanInterpreter.ActionResult.Succeeded());
            }
            case STOP_PLAN -> {
                queue.cancelPlan(planId);
                finishPlan(planId, reason, disposition);
            }
            case ASK -> {
                awaitingDecision.add(planId);
                notifyBlocked(planId, jobId, reason, workResult);
            }
        }
    }

    void notifyBlocked(long planId, long jobId, String reason) {
        notifyBlocked(planId, jobId, reason, Optional.empty());
    }

    void notifyBlocked(long planId, long jobId, String reason, Optional<TaskWorkResult> workResult) {
        notifyBlocked(planId, jobId, reason, workResult, false);
    }

    void reportWaiting(long planId, long jobId, String reason) {
        notifyBlocked(planId, jobId, reason, Optional.empty(), true);
    }

    private void notifyBlocked(
            long planId, long jobId, String reason, Optional<TaskWorkResult> workResult, boolean reportOnly) {
        Job job = queue.job(jobId).orElse(null);
        if (job == null) return;
        PlanRecord plan = queue.plan(planId).orElse(null);
        String goal = plan == null ? "" : plan.goal();
        // A structured plan emits its jobs one step at a time, so the pending count is not the work left; the
        // interpreter's committed path is. A flat plan has no path to count and keeps its pending jobs.
        PlanInterpreter.Remaining remaining;
        if (plan == null || plan.definition() == null) {
            long pending = queue.jobsOfPlan(planId).stream()
                    .filter(candidate -> candidate.state() == JobState.PENDING)
                    .count();
            remaining = PlanInterpreter.remaining((int) Math.min(Integer.MAX_VALUE, pending));
        } else {
            remaining = PlanInterpreter.remaining(plan.definition(), plan.cursor(), coordinator.planFacts(plan));
        }
        String bounded = QueueText.truncate(reason, QueueText.MAX_BLOCKED_REASON);
        boolean decision = queue.planStatus(planId) == PlanStatus.NEEDS_DECISION;
        BlockReport previous = blockedPlans.get(planId);
        if (previous == null || !previous.matches(jobId, bounded, decision)) {
            blockedPlans.put(planId, new BlockReport(jobId, bounded, queue.clock(), decision, false));
        }
        coordinator.publishPlanBlocked(
                planId,
                goal,
                jobId,
                job.tool(),
                bounded,
                remaining.actions(),
                remaining.exact(),
                workResult == null ? Optional.empty() : workResult,
                reportOnly);
    }

    void finishPlan(long id, String summary, boolean success) {
        finishPlan(id, summary, success ? TaskDisposition.SUCCESS : TaskDisposition.FAILED);
    }

    void finishPlan(long id, String summary, TaskDisposition disposition) {
        finishPlan(id, summary, disposition, Optional.empty());
    }

    void finishPlan(long id, String summary, TaskDisposition disposition, Optional<TaskWorkResult> workResult) {
        PlanRecord plan = queue.plan(id).orElse(null);
        if (plan == null) return;
        TaskDisposition terminal = disposition == null ? TaskDisposition.FAILED : disposition;
        String goal = plan.goal();
        // Read the step results before archiving removes the jobs. QueueSave still bounds the persisted archive
        // summary at 200 characters, so a reloaded archive may be shorter than the live event.
        String full = QueueText.finishedSummary(queue, id, summary);
        queue.archivePlan(id, terminal == TaskDisposition.SUCCESS, full);
        factories.entrySet().removeIf(entry -> queue.job(entry.getKey()).isEmpty());
        structuredFactories.remove(id);
        blockedPlans.remove(id);
        awaitingDecision.remove(id);
        coordinator.publishPlanFinished(id, goal, terminal, full, workResult == null ? Optional.empty() : workResult);
    }

    void maybeNoticeBlocked(GuardFacts facts, long noticeInterval, boolean activeJob) {
        if (activeJob) return;
        if (blockedSince < 0) blockedSince = queue.clock();
        if (queue.clock() - blockedSince < noticeInterval) return;
        for (PlanRecord plan : queue.plans()) {
            PlanStatus status = queue.planStatus(plan.id());
            if (status == PlanStatus.NEEDS_DECISION) {
                // A restored failed job and a pending job behind a failed prerequisite can both need an owner.
                List<Job> jobs = queue.jobsOfPlan(plan.id());
                Job failed = jobs.stream()
                        .filter(j -> Job.needsDecision(j)
                                || j.state() == JobState.FAILED && j.onFailure() == FailurePolicy.ASK)
                        .findFirst()
                        .orElse(null);
                if (failed != null) {
                    reportNewWait(failed, failed.result(), true);
                    continue;
                }
                jobs.stream()
                        .filter(j -> j.state() == JobState.PENDING && !QueuePolicy.dependenciesDone(queue, j))
                        .findFirst()
                        .ifPresent(
                                stuck -> reportNewWait(stuck, QueuePolicy.notReadyReason(queue, stuck, facts), true));
                continue;
            }
            if (status != PlanStatus.ACTIVE) continue;
            Job gating = queue.jobsOfPlan(plan.id()).stream()
                    .filter(j -> j.state() == JobState.PENDING
                            && j.retryAtTick() <= queue.clock()
                            && QueuePolicy.dependenciesDone(queue, j)
                            && !QueuePolicy.held(queue, j, facts))
                    .findFirst()
                    .orElse(null);
            if (gating == null) continue;
            if (QueuePolicy.ready(queue, gating, facts)) {
                blockedPlans.remove(plan.id());
                continue;
            }
            reportNewWait(gating, QueuePolicy.notReadyReason(queue, gating, facts), false);
        }
    }

    private void reportNewWait(Job job, String reason, boolean decision) {
        String bounded = QueueText.truncate(reason, QueueText.MAX_BLOCKED_REASON);
        BlockReport old = blockedPlans.get(job.planId());
        if (old == null || !old.matches(job.id(), bounded, decision)) reportWaiting(job.planId(), job.id(), bounded);
    }

    void remindDecisions() {
        long delay = queueSettings.tasks().queueDecisionReminderSec() * 20L;
        blockedPlans.forEach((planId, report) -> {
            if (!report.decision()
                    || report.reminded()
                    || queue.clock() - report.since() < delay
                    || queue.planStatus(planId) != PlanStatus.NEEDS_DECISION
                    || queue.job(report.jobId()).isEmpty()) {
                return;
            }
            PlanRecord plan = queue.plan(planId).orElseThrow();
            BlockReport reminder = new BlockReport(report.jobId(), report.reason(), report.since(), true, true);
            blockedPlans.put(planId, reminder);
            coordinator.publishPlanDecisionReminder(
                    plan,
                    report.jobId(),
                    report.reason(),
                    () -> blockedPlans.get(planId) == reminder
                            && queue.planStatus(planId) == PlanStatus.NEEDS_DECISION
                            && queue.job(report.jobId()).isPresent());
        });
    }

    static QueuedStep step(Job job) {
        return new QueuedStep(
                job.tool(),
                job.args(),
                job.priorityExplicit() ? job.priority() : null,
                job.guards(),
                job.onUnmet(),
                job.onFailure(),
                job.maxAttempts(),
                List.of(),
                job.principal(),
                job.creativeSensitive());
    }
}
