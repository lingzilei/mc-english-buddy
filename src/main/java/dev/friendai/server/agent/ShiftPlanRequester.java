package dev.friendai.server.agent;

import com.google.gson.JsonArray;
import dev.friendai.agent.autonomy.AutonomyFacts;
import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.agent.autonomy.FreeTimeLogEvents;
import dev.friendai.agent.autonomy.FreeTimeService;
import dev.friendai.agent.autonomy.PlanAdmission;
import dev.friendai.agent.autonomy.ReflexStep;
import dev.friendai.agent.autonomy.Shift;
import dev.friendai.agent.autonomy.ShiftBudget;
import dev.friendai.agent.autonomy.ShiftStopWhen;
import dev.friendai.agent.plan.PlanFailure;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.agent.plan.PlanSubject;
import dev.friendai.agent.plan.PlannerException;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.agent.route.PlanSignals;
import dev.friendai.agent.route.PlannerMode;
import dev.friendai.agent.route.PlanningDecision;
import dev.friendai.agent.route.PlanningPolicy;
import dev.friendai.agent.turn.PlannerAttempt;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Asks the planner for one free-time shift's plan and applies the answer: queue it, fall back to a deterministic
 * template, or close the shift. One request per shift, and an answer that arrives after the shift moved is dropped.
 */
final class ShiftPlanRequester {
    /** The duplicate guard the driver owns. */
    interface Refusal {
        Optional<String> check(CompanionEntity companion, boolean ownerGoalActive, List<ReflexStep> steps);
    }

    /**
     * The plan queue the driver owns, in both of the shapes a proposal and a template arrive in. {@code recordStart}
     * runs before the enqueue commits, so the shift's durable start is written before the plan's first task starts.
     */
    interface Queuer {
        Optional<Long> queueJson(
                UUID owner,
                CompanionEntity companion,
                String goal,
                JsonArray steps,
                int minutes,
                Map<String, TaskToolDefinition> tools,
                Runnable recordStart);

        Optional<Long> queueSteps(
                UUID owner,
                CompanionEntity companion,
                String goal,
                List<ReflexStep> steps,
                int minutes,
                Map<String, TaskToolDefinition> tools,
                Runnable recordStart);
    }

    /** Closing the shift the driver owns. */
    interface ShiftEnd {
        void finish(
                UUID owner,
                CompanionEntity companion,
                Shift shift,
                boolean success,
                String summary,
                ShiftStopWhen stopWhen,
                long nowMillis,
                boolean report);
    }

    /** One in-flight proposal. It owns its cancellation flag, so no callback reads a server-owned map off-thread. */
    static final class Request {
        private final java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean();

        private CompletableFuture<PlanProposal> proposal;

        void attach(CompletableFuture<PlanProposal> proposed) {
            proposal = proposed;
            if (isCancelled()) proposed.cancel(true);
        }

        void cancel() {
            cancelled.set(true);
            if (proposal != null) proposal.cancel(true);
        }

        boolean isCancelled() {
            return cancelled.get();
        }
    }

    /** The driver's book of in-flight requests: one per owner, and only the current one may be released. */
    interface PendingRequests {
        Request begin(UUID owner);

        void release(UUID owner, Request request);
    }

    /** What a late answer must still find true on the server thread before it applies itself. */
    interface Liveness {
        boolean acceptingWork();

        boolean isCurrent(UUID owner, CompanionEntity companion);

        /**
         * Whether the settings and the owner's presence, read now, still allow this shift's work to start. The planner
         * thinks for seconds, and the owner may switch free time off or log out with offline work disabled meanwhile.
         */
        PlanAdmission.Admission admitsWork(UUID owner, CompanionEntity companion);
    }

    /**
     * The deterministic plan for a shift the planner never answered. A shift the director chose is answered by its
     * own need's template. A shift that is the owner's own words is answered only by a plan for those words: its need
     * is what the general agenda found most urgent, so the need's template would be a different job. Empty means no
     * honest plan exists for this shift.
     */
    interface Fallbacks {
        Optional<List<ReflexStep>> forNeed(Shift shift, AutonomyFacts facts);

        Optional<List<ReflexStep>> forWish(Shift shift, AutonomyFacts facts);

        /** The translated line the owner hears when their own wish has no plan at all. */
        UserMessage wishRefusal(Shift shift);
    }

    private final CompanionSessions brains;
    private final FreeTimeService service;
    private final ShiftReporter reporter;
    private final AutonomyFactsBuilder facts;
    private final PlaceService placeService;
    private final Map<UUID, Integer> planEpoch;
    private final PendingRequests pending;
    private final Liveness liveness;
    private final Function<UUID, ShiftBudget> budgets;
    private final Map<String, TaskToolDefinition> taskTools;
    private final Map<String, TaskToolDefinition> planTools;
    private final Refusal refusal;
    private final Queuer queuer;
    private final PlanningPolicy planningPolicy;
    private final Supplier<PlannerMode> plannerMode;
    private final Fallbacks fallbacks;
    private final ShiftEnd end;

    ShiftPlanRequester(
            CompanionSessions brains,
            FreeTimeService service,
            ShiftReporter reporter,
            AutonomyFactsBuilder facts,
            PlaceService placeService,
            Map<UUID, Integer> planEpoch,
            PendingRequests pending,
            Liveness liveness,
            Function<UUID, ShiftBudget> budgets,
            Map<String, TaskToolDefinition> taskTools,
            Map<String, TaskToolDefinition> planTools,
            Refusal refusal,
            Queuer queuer,
            PlanningPolicy planningPolicy,
            Supplier<PlannerMode> plannerMode,
            Fallbacks fallbacks,
            ShiftEnd end) {
        this.brains = brains;
        this.service = service;
        this.reporter = reporter;
        this.facts = facts;
        this.placeService = placeService;
        this.planEpoch = planEpoch;
        this.pending = pending;
        this.liveness = liveness;
        this.budgets = budgets;
        this.taskTools = taskTools;
        this.planTools = planTools;
        this.refusal = refusal;
        this.queuer = queuer;
        this.planningPolicy = planningPolicy;
        this.plannerMode = plannerMode;
        this.fallbacks = fallbacks;
        this.end = end;
    }

    /**
     * Asks for one shift's plan.
     *
     * @param ownerWish the shift's goal is the owner's own words, so nothing but a plan for them may be queued and the
     *     owner hears the result either way
     */
    void request(UUID owner, CompanionEntity companion, long shiftId, int minutes, boolean ownerWish) {
        int epoch = planEpoch.getOrDefault(owner, 0);
        Caller caller = new Caller(owner, "", AccessLevel.OWNER);
        PlanSubject subject = new PlanSubject.FreeTimeShift(shiftId);
        PlanningDecision decision = planningPolicy.beforeTurn(PlanSignals.freeTimeShift(shiftId), plannerMode.get());
        if (!decision.required()) {
            brains.plannerDebug(owner, "planner disposition=given up: " + decision.reason());
            fallBackWithoutPlanner(owner, companion, shiftId, minutes, subject, decision.reason(), ownerWish);
            return;
        }
        Optional<PlannerInput> input = brains.plannerInputs(owner, companion).build(subject, caller, "");
        if (input.isEmpty()) {
            brains.plannerDebug(owner, "planner disposition=given up: the shift ended before it could be planned");
            logPlanner(owner, subject, "fallback", "no-input", 0L, 0L);
            return;
        }
        Request request = pending.begin(owner);
        logPlanner(owner, subject, "request", "", -1L, 0L);
        long startedAt = System.nanoTime();
        var proposalRequest = brains.propose(owner, input.get(), true, request::isCancelled);
        request.attach(proposalRequest);
        proposalRequest.whenComplete((proposal, error) -> brains.onServerThread(() -> {
            pending.release(owner, request);
            long durationMs = (System.nanoTime() - startedAt) / 1_000_000L;
            if (request.isCancelled() || epoch != planEpoch.getOrDefault(owner, 0)) {
                logPlanner(owner, subject, "fallback", "stale", durationMs, 0L);
                return; // a stop, a teleport, a death or a dismissal made this answer stale
            }
            if (!liveness.acceptingWork() || !liveness.isCurrent(owner, companion)) {
                logPlanner(owner, subject, "fallback", "stale", durationMs, 0L);
                return; // the runtime stopped, or this body is no longer the owner's companion
            }
            FreeTime state = service.state(owner);
            if (!state.on() || state.shift() == null || state.shift().id() != shiftId) {
                logPlanner(owner, subject, "fallback", "stale", durationMs, 0L);
                return; // stopped or replaced while the planner was thinking
            }
            if (liveness.admitsWork(owner, companion) instanceof PlanAdmission.Refused refusedNow) {
                // The settings or the owner's presence changed under the answer: nothing may start, and the
                // shift ends with the reason instead of waiting for a reply that will never be applied.
                brains.plannerDebug(
                        owner,
                        "planner disposition=refused: " + refusedNow.reason().code());
                logPlanner(owner, subject, "fallback", refusedNow.reason().code(), durationMs, 0L);
                // The owner is not told: switching free time off, or leaving without offline work, is the
                // answer, and a failure line would only contradict the setting they just chose.
                end.finish(
                        owner,
                        companion,
                        state.shift(),
                        false,
                        refusedNow.reason().summary(),
                        ShiftStopWhen.WORK_CONFLICTS,
                        FreeTimeDriver.now(),
                        false);
                return;
            }
            Optional<String> refused = error == null && proposal != null
                    ? refusal.check(companion, false, stepsOf(proposal.plan()))
                    : Optional.empty();
            if (refused.isPresent()) {
                Shift shift = state.shift();
                end.finish(
                        owner,
                        companion,
                        shift,
                        false,
                        "the queue already holds this work",
                        ShiftStopWhen.WORK_CONFLICTS,
                        FreeTimeDriver.now(),
                        true);
                brains.plannerDebug(owner, "planner disposition=refused: " + refused.get());
                logPlanner(owner, subject, "fallback", "refused", durationMs, 0L);
                return;
            }
            Optional<Long> plan = error != null || proposal == null
                    ? Optional.empty()
                    : queuer.queueJson(
                            owner,
                            companion,
                            state.shift().goal(),
                            proposal.stepsJson(),
                            minutes,
                            planTools,
                            () -> recordShiftStart(owner, companion));
            if (plan.isEmpty()) {
                long now = FreeTimeDriver.now();
                Throwable ownerError = error;
                if (ownerError == null && proposal != null) {
                    ownerError = new PlannerException(new PlanFailure(
                            PlanFailure.Code.STEPS_INVALID, "the proposed plan was refused by the queue", 1));
                }
                Throwable cause = PlanFailure.unwrap(error);
                String reason = cause instanceof PlannerException failure
                        ? "planner failed: " + failure.failure().code()
                        : "planner could not produce a usable plan";
                brains.plannerDebug(
                        owner,
                        error == null && proposal != null
                                ? "planner disposition=queue refused: the proposed plan was refused by the queue"
                                : "planner disposition=given up");
                String code = cause instanceof PlannerException failure
                        ? failure.failure().code().name()
                        : (proposal != null ? "STEPS_INVALID" : "REQUEST_FAILED");
                logPlanner(owner, subject, "failed", code, durationMs, 0L);
                AutonomyFacts f = facts.build(companion, owner, now, placeService);
                // The director may keep its hour moving with a deterministic template. The owner's own wish
                // is answered only by a plan for that wish; when none exists the failure is reported and the
                // shift ends without guessing at a different plan.
                Optional<List<ReflexStep>> template =
                        ownerWish ? fallbacks.forWish(state.shift(), f) : fallbacks.forNeed(state.shift(), f);
                if (template.isPresent()
                        && refusal.check(companion, false, template.get()).isEmpty()) {
                    Optional<Long> fallback = queuer.queueSteps(
                            owner,
                            companion,
                            state.shift().goal(),
                            template.get(),
                            minutes,
                            taskTools,
                            () -> recordShiftStart(owner, companion));
                    if (fallback.isPresent()) {
                        service.linkPlan(owner, fallback.get());
                        facts.invalidate(owner);
                        budgets.apply(owner).failed();
                        brains.plannerDebug(owner, "planner disposition=queued fallback");
                        logPlanner(owner, subject, "fallback", "template", durationMs, fallback.get());
                        return;
                    }
                }
                // The need did not fail, the planner could not draft work for it: only the director backs off.
                Shift shift = state.shift();
                // One line, not two: when the owner asked for this shift they get the specific failure reason
                // instead of the generic end report, which would say the same thing twice.
                end.finish(
                        owner,
                        companion,
                        shift,
                        false,
                        "no plan: " + reason,
                        ShiftStopWhen.WORK_CONFLICTS,
                        now,
                        !ownerWish);
                if (ownerWish) {
                    reporter.tell(owner, companion, PlanFailure.ownerMessage(ownerError));
                }
                budgets.apply(owner).failed();
                logPlanner(owner, subject, "fallback", "none", durationMs, 0L);
                return;
            }
            logPlanner(owner, subject, "delivered", "", durationMs, plan.get());
            service.linkPlan(owner, plan.get());
            facts.invalidate(owner);
            brains.plannerDebug(owner, "planner disposition=queued plan #" + plan.get());
        }));
    }

    /**
     * The shift the mode left unplanned: the deterministic plan the failure path would queue, or an honest end with the
     * reason. Free time is never left waiting for a reply that was never requested, and the owner's own wish is never
     * answered with a template for a different need.
     */
    private void fallBackWithoutPlanner(
            UUID owner,
            CompanionEntity companion,
            long shiftId,
            int minutes,
            PlanSubject subject,
            String reason,
            boolean ownerWish) {
        FreeTime state = service.state(owner);
        if (!state.on() || state.shift() == null || state.shift().id() != shiftId) {
            logPlanner(owner, subject, "fallback", "stale", 0L, 0L);
            return;
        }
        if (liveness.admitsWork(owner, companion) instanceof PlanAdmission.Refused refusedNow) {
            logPlanner(owner, subject, "fallback", refusedNow.reason().code(), 0L, 0L);
            end.finish(
                    owner,
                    companion,
                    state.shift(),
                    false,
                    refusedNow.reason().summary(),
                    ShiftStopWhen.WORK_CONFLICTS,
                    FreeTimeDriver.now(),
                    false);
            return;
        }
        long now = FreeTimeDriver.now();
        AutonomyFacts f = facts.build(companion, owner, now, placeService);
        Optional<List<ReflexStep>> template =
                ownerWish ? fallbacks.forWish(state.shift(), f) : fallbacks.forNeed(state.shift(), f);
        if (template.isPresent()
                && refusal.check(companion, false, template.get()).isEmpty()) {
            Optional<Long> fallback = queuer.queueSteps(
                    owner,
                    companion,
                    state.shift().goal(),
                    template.get(),
                    minutes,
                    taskTools,
                    () -> recordShiftStart(owner, companion));
            if (fallback.isPresent()) {
                service.linkPlan(owner, fallback.get());
                facts.invalidate(owner);
                budgets.apply(owner).failed();
                brains.plannerDebug(owner, "planner disposition=queued fallback");
                logPlanner(owner, subject, "fallback", "template", 0L, fallback.get());
                return;
            }
        }
        // The owner asked for this work and cannot be given it: one line says so, and the end report stays quiet
        // so the same thing is not said twice. A need the director chose is the director's disappointment alone.
        end.finish(
                owner,
                companion,
                state.shift(),
                false,
                "no plan: " + reason,
                ShiftStopWhen.WORK_CONFLICTS,
                now,
                !ownerWish);
        if (ownerWish) {
            reporter.tell(owner, companion, fallbacks.wishRefusal(state.shift()));
        }
        budgets.apply(owner).failed();
        logPlanner(owner, subject, "fallback", reason, 0L, 0L);
    }

    /** One durable planner record for the shift's consultation; the subject carries the shift id, never its text. */
    private void logPlanner(
            UUID owner, PlanSubject subject, String disposition, String code, long durationMs, long planId) {
        brains.logPlanner(owner, new PlannerAttempt(subject, 1, disposition, code, durationMs, planId));
    }

    /**
     * Writes the shift's durable start before its plan exists, so the first {@code task.start} never precedes the
     * shift. The plan id is not known yet; the end record carries it once the plan is linked.
     */
    private void recordShiftStart(UUID owner, CompanionEntity companion) {
        FreeTime state = service.state(owner);
        if (state.shift() == null || state.shift().planId() != 0) {
            return; // already recorded for this shift
        }
        brains.logFreeTime(FreeTimeLogEvents.start(
                owner,
                companion.getUUID(),
                brains.logSession(owner),
                0L,
                state.shift().need().name(),
                state.shift().goal()));
    }

    /**
     * A validated plan's executable actions in the shape the duplicate guard reads: every branch and repeat body is
     * included, so work nested behind a condition cannot slip past a queue that already holds it.
     */
    static List<ReflexStep> stepsOf(PlanDefinition plan) {
        List<ReflexStep> out = new java.util.ArrayList<>();
        for (QueuedStep step : plan.executableActions()) {
            out.add(new ReflexStep(step.tool(), step.args()));
        }
        return out;
    }
}
