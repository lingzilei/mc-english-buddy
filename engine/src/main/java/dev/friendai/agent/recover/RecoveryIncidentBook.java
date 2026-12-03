package dev.friendai.agent.recover;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntSupplier;

/**
 * The one blocked job a recovery episode belongs to, and the remedies already spent on it.
 *
 * <p>A plan that cannot continue opens an incident for the job it stopped at. Every later stand-alone failure is a
 * remedy of that incident, whatever tool started it and whatever the wording of the cause, so a chain of unrelated
 * jobs cannot reset the same blocker. The counter only takes account of facts that actually changed: the {@code
 * facts:} labels of an outcome are compared with digits erased, so a shifted coordinate or a different stack size
 * buys no new budget. When the failure limit is reached without progress, the companion reports the blocker once and stops trying.
 *
 * <p>This is a runtime memory, not persisted state: a reload starts a fresh episode, and an owner line, a successful
 * plan, a cancellation or a manually requested repair ends the current one.
 */
public final class RecoveryIncidentBook {
    static final int MAX_INCIDENTS = 8;
    static final int MAX_REMEDIES = 6;
    private static final int MAX_DETAIL = 120;
    private static final String FACTS_PREFIX = "facts: ";

    /** What the model and the owner line may read about the open incident. */
    public record View(long planId, long jobId, FailureKind kind, String detail, int failures, List<String> remedies) {
        public View {
            remedies = List.copyOf(remedies);
        }
    }

    private record Incident(
            long planId,
            long jobId,
            FailureKind kind,
            String detail,
            Set<String> evidence,
            int failures,
            List<String> remedies,
            boolean pauseReported) {
        Incident restarted() {
            return new Incident(planId, jobId, kind, detail, Set.of(), 0, List.of(), false);
        }
    }

    private final RecoveryAdvisor advisor;
    private final IntSupplier failureLimit;
    /** Insertion order is least recently touched first; re-touching an incident moves it to the end. */
    private final LinkedHashMap<String, Incident> incidents = new LinkedHashMap<>();

    private String activeKey;

    public RecoveryIncidentBook(RecoveryAdvisor advisor, IntSupplier failureLimit) {
        this.advisor = Objects.requireNonNull(advisor);
        this.failureLimit = Objects.requireNonNull(failureLimit);
    }

    /**
     * A plan cannot continue at one job. Repeating the same blocked job charges the same incident; a block names the
     * episode even when the plan's own failure arrived after other work.
     */
    public void blocked(long planId, long jobId, String tool, String reason, String extra) {
        Incident active = activeIncident();
        // A second plan that blocks while the first one is still stuck is another failed remedy, not a new episode:
        // otherwise every replacement plan would buy a fresh budget and the chain would never stop.
        boolean anotherPlanOrJob =
                active != null && active.planId() > 0 && (active.planId() != planId || active.jobId() != jobId);
        if (anotherPlanOrJob) {
            put(activeKey, charge(active, tool, evidenceOf(extra)));
            return;
        }
        Diagnosis diagnosis = advisor.diagnose(tool, reason, Set.of());
        String key = "plan:" + planId + ":" + jobId;
        Incident incident = incidents.getOrDefault(
                key,
                new Incident(
                        planId, jobId, diagnosis.kind(), detail(diagnosis, reason), Set.of(), 0, List.of(), false));
        put(key, charge(incident, tool, evidenceOf(extra)));
        activeKey = key;
    }

    /**
     * A task failed. While a plan incident is open this failure is one of its remedies. Stand-alone failures use
     * their diagnosed cause or, when unclassified, the exact reason scoped to their own tool.
     *
     * @param planId the queue plan that owned the task, or zero for a stand-alone job
     */
    public void failed(long planId, String tool, String summary, String extra) {
        Diagnosis diagnosis = advisor.diagnose(tool, summary, Set.of());
        Set<String> evidence = evidenceOf(extra);
        Incident active = activeIncident();
        // Everything that fails while a blocked plan is open is a remedy of that episode: the companion reaches for
        // another tool, another plan or another site, and none of it resets the blocker.
        boolean remedyOfTheOpenPlan = active != null && active.planId() > 0;
        if (remedyOfTheOpenPlan) {
            put(activeKey, charge(active, tool, evidence));
            return;
        }
        boolean unknown = diagnosis.kind() == FailureKind.UNKNOWN;
        if (unknown && planId == 0 && (summary == null || summary.isBlank())) {
            return;
        }
        String reason = detail(diagnosis, summary);
        String key = planId > 0
                ? "plan:" + planId + ":0"
                : unknown
                        ? "unknown:" + tool + ":" + summary.strip()
                        : "cause:" + diagnosis.kind().name() + ":" + normalize(reason);
        Incident incident = incidents.getOrDefault(
                key, new Incident(planId, 0, diagnosis.kind(), reason, Set.of(), 0, List.of(), false));
        put(key, charge(incident, tool, evidence));
        activeKey = key;
    }

    /** A tool started while the incident is open: one more remedy the owner can be told about. */
    public void attempted(String tool) {
        Incident active = activeIncident();
        if (active == null || tool == null || tool.isBlank()) {
            return;
        }
        put(
                activeKey,
                new Incident(
                        active.planId(),
                        active.jobId(),
                        active.kind(),
                        active.detail(),
                        active.evidence(),
                        active.failures(),
                        withRemedy(active.remedies(), tool),
                        active.pauseReported()));
    }

    /** A planner consultation that produced nothing is as much a spent remedy as a task that failed. */
    public void noProgress(long planId) {
        String key = incidentKeyFor(planId);
        if (key == null) {
            return;
        }
        Incident incident = incidents.get(key);
        put(key, charge(incident, "planner", Set.of()));
        activeKey = key;
    }

    /** An explicit repair request reopens the incident. Queuing a proposal alone does not prove progress. */
    public void repaired(long planId) {
        String key = incidentKeyFor(planId);
        if (key == null) return;
        put(key, incidents.get(key).restarted());
        activeKey = key;
    }

    /** A task succeeded: the incident's own job settles, and progress elsewhere resets its budget. */
    public void succeeded(long planId) {
        Incident active = activeIncident();
        if (active == null) {
            return;
        }
        if (active.planId() == planId) {
            remove(activeKey);
            return;
        }
        put(activeKey, active.restarted());
    }

    /** A plan that succeeded or was cancelled no longer needs recovery. */
    public void settled(long planId) {
        List<String> keys = new ArrayList<>();
        for (var entry : incidents.entrySet()) {
            if (entry.getValue().planId() == planId) {
                keys.add(entry.getKey());
            }
        }
        keys.forEach(this::remove);
    }

    /** The owner stopped the work: the episode is over and a later failure starts a fresh one. */
    public void cancelled() {
        incidents.clear();
        activeKey = null;
    }

    /** An explicit owner line makes another attempt eligible; it is the owner's decision, not the model's. */
    public void ownerSpoke() {
        Incident active = activeIncident();
        if (active == null) {
            return;
        }
        put(activeKey, active.restarted());
    }

    public Optional<View> active() {
        return Optional.ofNullable(activeIncident())
                .map(incident -> new View(
                        incident.planId(),
                        incident.jobId(),
                        incident.kind(),
                        incident.detail(),
                        incident.failures(),
                        incident.remedies()));
    }

    /** The open incident has spent its whole budget without a relevant fact changing. */
    public boolean paused() {
        Incident active = activeIncident();
        return active != null && active.failures() >= failureLimit.getAsInt();
    }

    /** A spent incident is reported once until its evidence changes or the owner reopens it. */
    public Optional<View> takePauseReport() {
        Incident active = activeIncident();
        if (!paused() || active.pauseReported()) return Optional.empty();
        put(
                activeKey,
                new Incident(
                        active.planId(),
                        active.jobId(),
                        active.kind(),
                        active.detail(),
                        active.evidence(),
                        active.failures(),
                        active.remedies(),
                        true));
        return active();
    }

    /** How many incidents are remembered; the bound keeps a long session from growing this book. */
    int size() {
        return incidents.size();
    }

    private Incident activeIncident() {
        return activeKey == null ? null : incidents.get(activeKey);
    }

    private String incidentKeyFor(long planId) {
        if (activeKey != null) {
            Incident active = incidents.get(activeKey);
            if (active != null && active.planId() == planId) {
                return activeKey;
            }
        }
        for (var entry : incidents.entrySet()) {
            if (entry.getValue().planId() == planId) {
                return entry.getKey();
            }
        }
        return null;
    }

    private void put(String key, Incident incident) {
        incidents.remove(key);
        incidents.put(key, incident);
        while (incidents.size() > MAX_INCIDENTS) {
            String eldest = incidents.keySet().iterator().next();
            incidents.remove(eldest);
            if (eldest.equals(activeKey)) {
                activeKey = null;
            }
        }
    }

    private void remove(String key) {
        incidents.remove(key);
        if (key.equals(activeKey)) {
            activeKey = null;
        }
    }

    /**
     * One failure. A fact label this incident has not seen before is real progress and starts the budget again;
     * anything else is another attempt at the same blocker. The first failure only establishes the baseline, because
     * there is nothing yet to compare it with.
     */
    private static Incident charge(Incident incident, String tool, Set<String> evidence) {
        boolean newEvidence = !incident.evidence().isEmpty()
                && evidence.stream().anyMatch(label -> !incident.evidence().contains(label));
        Set<String> known = new LinkedHashSet<>(incident.evidence());
        known.addAll(evidence);
        int failures = newEvidence ? 1 : incident.failures() + 1;
        return new Incident(
                incident.planId(),
                incident.jobId(),
                incident.kind(),
                incident.detail(),
                known,
                failures,
                withRemedy(incident.remedies(), tool),
                !newEvidence && incident.pauseReported());
    }

    private static List<String> withRemedy(List<String> remedies, String tool) {
        if (tool == null || tool.isBlank() || remedies.contains(tool)) {
            return remedies;
        }
        List<String> next = new ArrayList<>(remedies);
        if (next.size() >= MAX_REMEDIES) {
            next.remove(0);
        }
        next.add(tool);
        return List.copyOf(next);
    }

    private static String detail(Diagnosis diagnosis, String summary) {
        String source = diagnosis.kind() == FailureKind.UNKNOWN ? summary : diagnosis.detail();
        String detail = source == null ? "" : source.strip();
        if (detail.length() > MAX_DETAIL) {
            detail = detail.substring(0, MAX_DETAIL);
        }
        return detail.isEmpty() ? "unclear cause" : detail;
    }

    /**
     * The fact labels of an outcome: {@code facts: +2 cobblestone, empty slots 12 (was 15)} becomes {@code [+
     * cobblestone, empty slots (was )]}. Counts are erased so the same fact at a different size is not progress.
     */
    static Set<String> evidenceOf(String extra) {
        if (extra == null) {
            return Set.of();
        }
        int at = extra.indexOf(FACTS_PREFIX);
        if (at < 0) {
            return Set.of();
        }
        String facts = extra.substring(at + FACTS_PREFIX.length());
        int end = facts.indexOf("; ");
        if (end >= 0) {
            facts = facts.substring(0, end);
        }
        Set<String> labels = new LinkedHashSet<>();
        for (String fact : facts.split(",")) {
            String label = eraseCounts(fact).replaceAll("\\s+", " ").strip();
            if (!label.isEmpty()) {
                labels.add(label);
            }
        }
        return labels;
    }

    private static String normalize(String text) {
        return text == null
                ? ""
                : eraseCounts(text).replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    /**
     * Erases a standalone number, so a shifted coordinate, a count or a stack size reads as the same text, while a
     * digit that is part of a name ({@code minecraft:item_3}, {@code oak_log2}) stays and keeps the names distinct.
     */
    private static String eraseCounts(String text) {
        return text.replaceAll("(?<!\\w)\\d+(?!\\w)", "");
    }
}
