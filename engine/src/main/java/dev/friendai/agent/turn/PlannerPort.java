package dev.friendai.agent.turn;

import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.agent.plan.PlanSubject;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * What the brain needs to consult the planner: build the input for one subject from the world, ask, and queue the
 * answer. The methods that touch the world run on the brain's scheduler thread; {@link #propose} may complete on any
 * thread.
 */
public interface PlannerPort {
    /** A deterministic refusal, with a stable diagnostic code and the supported recovery path for the model. */
    record Refusal(String code, String guidance) {}

    /** Checks whether a proposal can be applied before input creation spends a replan attempt. */
    default Optional<Refusal> preflight(PlanSubject subject, Caller caller) {
        return Optional.empty();
    }

    /**
     * The same check for a turn that captured what the player pointed at. A port that needs the pointed target to
     * know whether a reference can be resolved overrides this; the rest keep the plain behaviour.
     */
    default Optional<Refusal> preflight(PlanSubject subject, Caller caller, UtteranceReferent referent) {
        return preflight(subject, caller);
    }

    PlannerPort NONE = new PlannerPort() {
        @Override
        public Optional<PlannerInput> inputFor(PlanSubject subject, Caller caller, String failure) {
            return Optional.empty();
        }

        @Override
        public CompletableFuture<PlanProposal> propose(PlannerInput input) {
            return CompletableFuture.failedFuture(new IllegalStateException("no planner"));
        }

        @Override
        public ToolResult apply(Caller caller, PlanSubject subject, PlanProposal proposal) {
            return ToolResult.error("no planner");
        }
    };

    /**
     * Whether this queue plan still exists for this companion and its principal holds every step's access, so a
     * failed or blocked step may be repaired. A cancelled plan or one whose principal lost access answers false
     * and is never named as a planning subject. Ports that cannot inspect a queue keep the permissive default.
     */
    default boolean ownsPlan(long planId) {
        return true;
    }

    /**
     * The planner input for one subject, or empty when its prerequisite is gone: no goal, no queued plan, or a shift
     * that already ended.
     */
    Optional<PlannerInput> inputFor(PlanSubject subject, Caller caller, String failure);

    /**
     * The same input for a turn that captured what the player pointed at, so the planner sees it as current
     * observation. Ports that cannot use it keep the plain behaviour.
     */
    default Optional<PlannerInput> inputFor(
            PlanSubject subject, Caller caller, String failure, UtteranceReferent referent) {
        return inputFor(subject, caller, failure);
    }

    CompletableFuture<PlanProposal> propose(PlannerInput input);

    /**
     * The same consultation, told when the turn it serves has been stopped so it neither retries nor delivers. Ports
     * that cannot observe the turn keep the plain behaviour.
     */
    default CompletableFuture<PlanProposal> propose(PlannerInput input, BooleanSupplier cancelled) {
        return propose(input);
    }

    default CompletableFuture<PlanProposal> propose(
            PlannerInput input, BooleanSupplier cancelled, Supplier<RequestTelemetry> telemetry) {
        return propose(input, cancelled);
    }

    /**
     * Checks a proposal without queuing anything, for a turn that only shows the plan to the owner. Ports without a
     * separate validator keep the permissive default; the queueing call re-checks everything at approval time.
     */
    default ToolResult validate(Caller caller, PlanSubject subject, PlanProposal proposal) {
        return ToolResult.ok("");
    }

    /**
     * Queues the proposal with the caller's access. A subject that targets a queued plan repairs that plan; every
     * other subject enqueues a new plan and never touches the goal's own. Never throws for a bad plan: the result
     * carries the error.
     */
    ToolResult apply(Caller caller, PlanSubject subject, PlanProposal proposal);
}
