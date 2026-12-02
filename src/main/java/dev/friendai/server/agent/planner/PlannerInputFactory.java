package dev.friendai.server.agent.planner;

import com.google.gson.JsonObject;
import dev.friendai.agent.autonomy.AutonomousWork;
import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.agent.autonomy.FreeTimeService;
import dev.friendai.agent.autonomy.Shift;
import dev.friendai.agent.autonomy.ShiftStopWhen;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalBoard;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.plan.PlanShape;
import dev.friendai.agent.plan.PlanSubject;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.agent.plan.PlannerObjective;
import dev.friendai.agent.plan.PlannerScope;
import dev.friendai.agent.plan.PlannerToolDigest;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.turn.UtteranceReferent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.PlanFingerprint;
import dev.friendai.execution.queue.PlanRecord;
import dev.friendai.execution.queue.QueueText;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.places.PlaceText;
import dev.friendai.foundation.places.Place;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.agent.CompanionPerception;
import dev.friendai.server.agent.CompanionSession;
import dev.friendai.server.agent.FreeTimeDriver;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.task.queue.CompanionGuardFacts;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Builds every planner input from one place. The brain, recovery and free time differ only in the objective and the
 * tool scope their {@link PlanSubject} implies; the shared fields — world, tools, knowledge, queue, lessons and the
 * target plan — are filled once here, so a field cannot drift between callers.
 *
 * <p>One instance is bound to one companion's live session and must be built and asked on the server thread.
 */
public final class PlannerInputFactory {
    private final CompanionEntity companion;
    private final Supplier<PerceptionContext> perception;
    private final Map<String, TaskToolDefinition> planTools;
    private final Supplier<List<Place>> places;
    private final Supplier<GoalBoard> goals;
    private final Supplier<ServerConfig> config;
    /**
     * The verified receipts of one objective: goal id, plan id and the current tick in, the facts that prove them out.
     * A receipt for other work is never offered to the planner.
     */
    private final VerifiedFacts verifiedFacts;

    private final Supplier<FreeTimeService> freeTime;
    /** Conversation and durable-memory evidence for one consultation, built by the same session that feeds the reply. */
    private final CompanionSession.DialogueEvidence evidence;

    /** The verified facts one planner objective may cite, asked for that objective's own goal and plan. */
    @FunctionalInterface
    public interface VerifiedFacts {
        VerifiedFacts NONE = (goalId, planId, now) -> List.of();

        List<String> forObjective(long goalId, long planId, long now);
    }

    public PlannerInputFactory(
            CompanionEntity companion,
            Supplier<PerceptionContext> perception,
            Map<String, TaskToolDefinition> planTools,
            Supplier<List<Place>> places,
            Supplier<GoalBoard> goals,
            Supplier<ServerConfig> config,
            VerifiedFacts verifiedFacts,
            Supplier<FreeTimeService> freeTime) {
        this(
                companion,
                perception,
                planTools,
                places,
                goals,
                config,
                verifiedFacts,
                freeTime,
                CompanionSession.DialogueEvidence.NONE);
    }

    public PlannerInputFactory(
            CompanionEntity companion,
            Supplier<PerceptionContext> perception,
            Map<String, TaskToolDefinition> planTools,
            Supplier<List<Place>> places,
            Supplier<GoalBoard> goals,
            Supplier<ServerConfig> config,
            VerifiedFacts verifiedFacts,
            Supplier<FreeTimeService> freeTime,
            CompanionSession.DialogueEvidence evidence) {
        this.companion = companion;
        this.perception = perception;
        this.planTools = planTools;
        this.places = places;
        this.goals = goals;
        this.config = config;
        this.verifiedFacts = verifiedFacts == null ? VerifiedFacts.NONE : verifiedFacts;
        this.freeTime = freeTime;
        this.evidence = evidence == null ? CompanionSession.DialogueEvidence.NONE : evidence;
    }

    /**
     * Tools a subject must never plan with. Only a free-time shift has any: its rails, plus every building tool while
     * {@code autonomy.allowBuilding} is off. The choice is made here, when the request is built, so a setting switched
     * while a proposal waits for an answer is read again on the next shift.
     */
    public Set<String> denied(PlanSubject subject) {
        if (!(subject instanceof PlanSubject.FreeTimeShift)) return Set.of();
        Map<String, ToolGroup> groups = new LinkedHashMap<>();
        planTools.forEach(
                (name, definition) -> groups.put(name, definition.catalogMeta().group()));
        Set<String> marked = new java.util.HashSet<>();
        planTools.forEach((name, definition) -> {
            if (definition.queueTraits().builds()) marked.add(name);
        });
        return AutonomousWork.denied(
                FreeTimeDriver.DENIED, PlannerScope.buildingTools(groups, marked), config.get().autonomy.allowBuilding);
    }

    /** The input for one subject, or empty when its prerequisite is gone. */
    public Optional<PlannerInput> build(PlanSubject subject, Caller caller, String failure) {
        return build(subject, caller, failure, null);
    }

    /**
     * The input for one subject with what the player pointed at, when the turn captured it. The pointed target is
     * current observation: it grounds "this block" or "there" in the same world block the reply prompt sees.
     */
    public Optional<PlannerInput> build(
            PlanSubject subject, Caller caller, String failure, UtteranceReferent referent) {
        if (subject == null || caller == null) return Optional.empty();
        String reason = failure == null ? "" : failure;
        if (subject instanceof PlanSubject.OwnerOrder order) return order(order, caller, reason, referent);
        if (subject instanceof PlanSubject.ActiveGoal goal) {
            return goalObjective(subject, goal.goalId(), goal.unmet(), caller, reason, referent);
        }
        if (subject instanceof PlanSubject.TroubledPlan trouble) return plan(trouble, caller, reason, referent);
        if (subject instanceof PlanSubject.FreeTimeShift shift) return shift(shift, caller, reason, referent);
        return Optional.empty();
    }

    private Optional<PlannerInput> order(
            PlanSubject.OwnerOrder subject, Caller caller, String failure, UtteranceReferent referent) {
        if (subject.text().isBlank()) return Optional.empty();
        return Optional.of(base(subject, PlannerObjective.forOrder(subject.text()), caller, failure, 0L, "", referent));
    }

    /**
     * A goal subject plans a new plan for the goal; it never targets the goal's current plan, because the policy only
     * names a goal whose plan is absent or has no queued work.
     */
    private Optional<PlannerInput> goalObjective(
            PlanSubject subject,
            long goalId,
            List<String> unmet,
            Caller caller,
            String failure,
            UtteranceReferent referent) {
        Goal goal = findGoal(goalId);
        if (goal == null || goal.status() != GoalStatus.ACTIVE) return Optional.empty();
        return Optional.of(base(subject, PlannerObjective.forGoal(goal, unmet), caller, failure, 0L, "", referent));
    }

    private Optional<PlannerInput> plan(
            PlanSubject.TroubledPlan subject, Caller caller, String failure, UtteranceReferent referent) {
        PlanRecord plan = queue().plan(subject.planId()).orElse(null);
        if (plan == null) return Optional.empty();
        String reason = failure.isBlank() ? subject.failure() : failure;
        String pending = plan.cursor() == null ? "" : plan.cursor().pendingActionPath();
        return Optional.of(base(
                subject,
                PlannerObjective.forPlan(plan, linkedGoal(plan.id())),
                caller,
                reason,
                plan.id(),
                pending,
                referent,
                declaredStepTools(plan)));
    }

    /**
     * The tools a plan's own tree declares. A plan replaced before its first job exists has no jobs to name its steps,
     * so the repair scope reads the tree itself; a plan whose jobs exist keeps only what they name.
     */
    private Set<String> declaredStepTools(PlanRecord plan) {
        if (plan.definition() == null || !queue().jobsOfPlan(plan.id()).isEmpty()) {
            return Set.of();
        }
        Set<String> tools = new LinkedHashSet<>();
        plan.definition().executableActions().forEach(step -> tools.add(step.tool()));
        return tools;
    }

    private Optional<PlannerInput> shift(
            PlanSubject.FreeTimeShift subject, Caller caller, String failure, UtteranceReferent referent) {
        FreeTimeService service = freeTime == null ? null : freeTime.get();
        UUID owner = companion.ownerUuid();
        if (service == null || owner == null) return Optional.empty();
        FreeTime state = service.state(owner);
        Shift shift = state == null ? null : state.shift();
        if (shift == null || shift.id() != subject.shiftId()) return Optional.empty();
        return Optional.of(
                base(subject, PlannerObjective.forShift(shift, lessons(state)), caller, failure, 0L, "", referent));
    }

    private Optional<Goal> linkedGoal(long planId) {
        GoalBoard board = goals == null ? null : goals.get();
        if (board == null) return Optional.empty();
        return board.all().stream().filter(goal -> goal.planId() == planId).findFirst();
    }

    private Goal findGoal(long goalId) {
        GoalBoard board = goals == null ? null : goals.get();
        if (board == null) return null;
        return board.find(goalId).orElse(null);
    }

    private PlannerInput base(
            PlanSubject subject,
            Goal objective,
            Caller caller,
            String failure,
            long targetPlanId,
            String pendingNodePath,
            UtteranceReferent referent) {
        return base(subject, objective, caller, failure, targetPlanId, pendingNodePath, referent, Set.of());
    }

    /** As above, with the tools a plan declares in its own tree when no job has been emitted from it yet. */
    private PlannerInput base(
            PlanSubject subject,
            Goal objective,
            Caller caller,
            String failure,
            long targetPlanId,
            String pendingNodePath,
            UtteranceReferent referent,
            Set<String> declaredStepTools) {
        ServerConfig settings = config.get();
        boolean shift = subject instanceof PlanSubject.FreeTimeShift;
        Set<String> denied = denied(subject);
        Map<String, TaskToolDefinition> source = planTools;
        Map<String, ToolGroup> groups = new LinkedHashMap<>();
        source.forEach(
                (name, definition) -> groups.put(name, definition.catalogMeta().group()));
        Set<String> planStepTools = new LinkedHashSet<>();
        if (subject instanceof PlanSubject.TroubledPlan troubled) {
            // Every job of the plan, not only the pending ones, so the tool of the step that failed stays available.
            for (Job job : queue().jobsOfPlan(troubled.planId())) {
                planStepTools.add(job.tool());
            }
        }
        Set<String> scoped = PlannerScope.toolNames(subject, groups, planStepTools, declaredStepTools);
        Map<String, TaskToolDefinition> visible = new LinkedHashMap<>();
        source.forEach((name, definition) -> {
            if (!denied.contains(name) && caller.access().allows(definition.minAccess())) {
                visible.put(name, definition);
            }
        });
        Map<String, JsonObject> schemas = new LinkedHashMap<>();
        Map<String, UnaryOperator<JsonObject>> normalizers = new LinkedHashMap<>();
        List<PlannerToolDigest.Tool> described = new ArrayList<>();
        visible.forEach((name, definition) -> {
            if (scoped.contains(name)) {
                schemas.put(name, definition.schema());
                normalizers.put(name, definition.normalizer());
                described.add(new PlannerToolDigest.Tool(name, definition.description(), definition.schema()));
            }
        });
        List<Place> known =
                settings.places.enabled && caller.access().allows(AccessLevel.TRUSTED) ? places.get() : List.of();
        // A follow-up that points back at the conversation or at what the companion remembers needs both blocks; they
        // come from the session that already builds them for the reply prompt, so the planner can ground a reference
        // without ever seeing more than the model would.
        CompanionSession.Dialogue dialogue;
        try {
            dialogue = evidence.forCaller(caller, subject instanceof PlanSubject.OwnerOrder order ? order.text() : "");
        } catch (RuntimeException unavailable) {
            dialogue = CompanionSession.Dialogue.of(List.of(), "");
        }
        // allTools is the parser's "known" list and stays the full usable set, while schemas is what this occasion may
        // actually use: a real tool outside a repair's scope is then reported as unusable, not as unknown.
        return new PlannerInput(
                objective,
                new CompanionPerception(companion, perception).describe(caller, Optional.ofNullable(referent)),
                PlannerToolDigest.build(described),
                PlaceText.planner(known, settings.places.plannerLimit),
                detailedQueue(shift, targetPlanId),
                objective.lessons(),
                failure,
                schemas,
                visible.keySet(),
                shift ? List.of() : verifiedFor(subject, caller, targetPlanId),
                List.of(),
                0,
                targetPlanId,
                targetPlanId == 0 ? "" : PlanFingerprint.of(queue(), targetPlanId),
                pendingNodePath,
                normalizers,
                dialogue.dialogue(),
                dialogue.remembered(),
                shape(subject));
    }

    private Optional<String> detailedQueue(boolean shift, long targetPlanId) {
        // Ordinary plans already see a queue summary in world perception; repairs need the target tree and arguments.
        if (!shift && targetPlanId == 0) return Optional.empty();
        CompanionGuardFacts facts = new CompanionGuardFacts(companion);
        facts.refresh();
        Long target = targetPlanId == 0 ? null : targetPlanId;
        return Optional.of(QueueText.show(queue(), facts, target, 20, false));
    }

    private JobQueue queue() {
        return companion.executionCoordinator().queue();
    }

    /**
     * What the occasion can commit. A repair of a started plan commits through {@code queue_edit action=replace}, which
     * takes flat actions only; a whole unstarted tree is replaced through {@code PlanPatch.apply}, which keeps the
     * grammar. This is the same decision {@code PlanPatchPolicy.rejectPlan} applies at commit time, answered before the planner
     * spends a round trip.
     */
    private PlanShape shape(PlanSubject subject) {
        if (!(subject instanceof PlanSubject.TroubledPlan troubled)) return PlanShape.TREE;
        PlanRecord plan = queue().plan(troubled.planId()).orElse(null);
        // The same two paths PlanPatchPolicy answers at commit time: nothing started replaces the whole tree, which
        // accepts the full grammar, while a started plan is repaired in place by a flat replacement.
        return plan != null
                        && plan.definition() != null
                        && queue().jobsOfPlan(plan.id()).isEmpty()
                ? PlanShape.TREE
                : PlanShape.ACTIONS;
    }

    /**
     * The receipts one objective may cite: those of the goal it serves or the plan it repairs. An order the owner just
     * gave names no goal yet, so it inherits nothing and must arrange its own evidence. A caller below trusted sees
     * nothing either, because the receipts describe what the owner asked the companion to do.
     */
    private List<String> verifiedFor(PlanSubject subject, Caller caller, long targetPlanId) {
        if (!caller.access().allows(AccessLevel.TRUSTED)) {
            return List.of();
        }
        long goalId = 0;
        long planId = targetPlanId;
        if (subject instanceof PlanSubject.ActiveGoal goal) {
            goalId = goal.goalId();
        } else if (subject instanceof PlanSubject.TroubledPlan troubled) {
            planId = troubled.planId();
        }
        if (goalId == 0 && planId == 0) {
            return List.of();
        }
        return verifiedFacts.forObjective(goalId, planId, companion.level().getGameTime());
    }

    /** The lessons a free-time shift starts from: its own, plus the newest failure worth avoiding. */
    private static List<String> lessons(FreeTime state) {
        List<String> lessons = new ArrayList<>(state.lessons());
        state.history().stream()
                .filter(record -> !record.success())
                .filter(record -> record.stopWhen() != ShiftStopWhen.OWNER_BACK
                        && record.stopWhen() != ShiftStopWhen.OWNER_SPOKE
                        && record.stopWhen() != ShiftStopWhen.OWNER_PAUSED)
                .findFirst()
                .ifPresent(record ->
                        lessons.add("Most recent failed activity: " + record.goal() + ": " + record.summary()));
        return lessons;
    }
}
