package dev.friendai.execution.queue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The link between an automatic prerequisite remedy and the step it was inserted for. It is derived from the saved
 * queue alone rather than kept beside it, so a reload cannot let a released, replaced or cancelled step leave its
 * remedy paused forever: a direct job is a remedy exactly when one plan step names it as the prerequisite inserted
 * through {@link JobQueue#insertPrerequisite}, and that shape is the one the save already records (the remedy is
 * a newer direct job, it inherits any earlier dependencies, and only the blocked step names it).
 */
public final class AutomaticRepairs {
    /** Most remedies one queue may carry; the coordinator's own tracking uses the same bound. */
    public static final int MAX_REPAIRED = 64;

    /** One remedy and the step it exists for. */
    public record Repair(long remedy, long blocked) {}

    private AutomaticRepairs() {}

    /**
     * Every remedy in the queue, ordered by the step that needs it. A direct (plan-less) job qualifies when exactly one
     * plan step depends on it, in any state, so a dependency an owner created between two direct jobs is never
     * mistaken for a remedy.
     */
    public static List<Repair> of(JobQueue queue) {
        if (queue == null) return List.of();
        List<Job> jobs = queue.jobs();
        List<Repair> found = new ArrayList<>();
        for (Job remedy : jobs) {
            if (remedy.planId() != 0 || JobQueue.terminal(remedy)) continue;
            if (found.size() >= MAX_REPAIRED) break;
            Job blocked = null;
            int dependents = 0;
            for (Job other : jobs) {
                if (other.id() == remedy.id() || !other.after().contains(remedy.id())) continue;
                dependents++;
                // A settled or running dependent is still the step that named this row: being cancelled, replaced or
                // finished with the plan is exactly when its remedy must be settled too. The id is taken even after a
                // plan cleanup rewrote the row, because it is the only step the queue has left to name.
                if (namesRemedy(other, remedy)) blocked = other;
            }
            if (dependents == 1 && blocked != null) found.add(new Repair(remedy.id(), blocked.id()));
        }
        return List.copyOf(found);
    }

    /** Also includes a failed remedy kept as the reason its step cannot run. Used before replacing that step. */
    static boolean isPrerequisiteOf(JobQueue queue, Job blocked, long id) {
        Job remedy = queue.job(id).orElse(null);
        return remedy != null
                && remedy.planId() == 0
                && namesRemedy(blocked, remedy)
                && queue.jobs().stream()
                        .noneMatch(other ->
                                other.id() != blocked.id() && other.after().contains(id));
    }

    private static boolean namesRemedy(Job blocked, Job remedy) {
        return blocked.id() < remedy.id() && blocked.after().containsAll(remedy.after());
    }

    /** The step a remedy was inserted for, or empty when the job is not a remedy. */
    public static Optional<Long> blockedFor(JobQueue queue, long remedyId) {
        for (Repair repair : of(queue)) if (repair.remedy() == remedyId) return Optional.of(repair.blocked());
        return Optional.empty();
    }
}
