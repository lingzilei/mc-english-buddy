package dev.friendai.task;

import dev.friendai.debug.DebugTarget;
import dev.friendai.debug.WorkSet;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.PlanRepair;
import dev.friendai.features.places.PlaceCandidate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** A long-running activity of the companion. {@code describe()} and {@code resultSummary()} are English, LLM-facing. */
public interface Task {
    String type();

    void start(TaskContext c);

    TaskStatus tick(TaskContext c);

    void stop(TaskContext c);

    /**
     * Releases task-owned state when the task reaches a terminal status: success, failure, a timeout, a crash or a
     * failed start. The runner calls it exactly once per activation and an implementation must be idempotent.
     * Cancellation uses {@link #stop} instead, so effects that only make sense for a cancel stay there.
     */
    default void onTerminal(TaskContext c) {}

    /** A prerequisite for full stock and whether a failed acquisition may release the original step. */
    record QueuedStock(PlanRepair.Item item, boolean allowPartial) {}

    /** Prepares carried stock before an opted-in queued task starts, then reports what still needs acquisition. */
    default Optional<QueuedStock> prepareQueuedStock(TaskContext c) {
        return Optional.empty();
    }

    /**
     * What this task still needs from the bag, by item id, so a pillar or bridge never spends it. Composed with the
     * plan's own remaining needs by the runner; a task that needs nothing in particular returns the default.
     */
    default Map<String, Integer> materialNeeds(TaskContext context) {
        return Map.of();
    }

    /** Materials held for a verified return trip; separate from work needs so only that trip may spend them. */
    default Map<String, Integer> travelMaterialNeeds(TaskContext context) {
        return Map.of();
    }

    String describe();

    String resultSummary();

    /** A compact account of requested work and the evidence actually verified at the task's last transition. */
    default Optional<TaskWorkResult> workResult() {
        return Optional.empty();
    }

    /** Concrete block targets for the debug overlay while this task is running; empty when it has none. */
    default List<DebugTarget> debugTargets() {
        return List.of();
    }

    /** Immutable, task-owned snapshot of its complete planned work, when the task exposes one. */
    default List<WorkSet> debugWorkSets() {
        return List.of();
    }

    /** One status line for the movement debug view: what the task is doing, why it is blocked, how many tries. */
    default String debugStatus() {
        return "";
    }

    /** Whether a {@code stop} aimed at this tool name means this task; the runner also matches the name it started it under. */
    default boolean matches(String name) {
        return type().equals(name);
    }

    /** Whether the brain should hear about this task finishing or being cancelled. */
    default boolean emitsEvents() {
        return true;
    }

    /** Open-ended tasks (follow, stay) are exempt from the task timeout. */
    default boolean hasTimeout() {
        return true;
    }

    /**
     * A value that changes only when the task made real progress; {@link ProgressWatch#UNKNOWN} means the task does
     * not expose a signal and only the outer timeout applies.
     */
    default long progressStamp() {
        return ProgressWatch.UNKNOWN;
    }

    /** How long the task has legitimately been waiting, or a negative value when it is not waiting. */
    default int waitingTicks() {
        return -1;
    }

    /** The task's own deadline for the current wait, or zero when the wait has no deadline of its own. */
    default int waitingLimitTicks() {
        return 0;
    }

    /** The task-specific checkpoint payload, or null when this task is not restored after a reload. */
    default String saveData() {
        return null;
    }

    /**
     * A follow-up task that undoes what a cancel cannot undo at once, such as a build's scaffold. The runner starts it
     * in place of the default activity. Null when the task leaves nothing behind.
     */
    default Task cleanupAfterCancel(TaskContext c) {
        return null;
    }

    /**
     * The place this task noticed while it worked, remembered once the task succeeds; null when there is nothing
     * worth remembering. A task reports the site it acted on, not the companion's position.
     */
    default PlaceCandidate placeCandidate() {
        return null;
    }
}
