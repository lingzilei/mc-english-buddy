package dev.friendai.agent.turn;

import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.foundation.conversation.Audience;
import java.util.Optional;
import java.util.UUID;

/** Something the companion's brain should react to. Prompt lines are English, LLM-facing. */
public sealed interface BrainEvent {
    /** The line used by the debug log, without a role. */
    String toPromptLine();

    /** The line the model sees in a turn that acts for {@code speaker}. */
    default String toPromptLine(AccessLevel speaker) {
        return toPromptLine();
    }

    /** The suffix an event line gets when the agent layer has facts or a diagnosis to add. */
    private static String withExtra(String extra) {
        return extra == null || extra.isBlank() ? "" : " " + extra;
    }

    enum Source {
        CHAT,
        VOICE
    }

    record SkillOutcome(
            String outcomeId, dev.friendai.foundation.teaching.TeachingContext.OutcomeKind kind, String summary)
            implements BrainEvent {
        public SkillOutcome {
            if (outcomeId == null || outcomeId.length() > 120 || kind == null)
                throw new IllegalArgumentException("Invalid outcome.");
            summary = summary == null ? "" : summary.substring(0, Math.min(summary.length(), 512));
        }

        @Override
        public String toPromptLine() {
            return "[event] completed work outcome: " + kind + ": " + summary
                    + ". If a reusable procedure was learned, manage_skill may save it. Personal facts belong in remember. "
                    + "Do not create another goal or shift just to teach yourself. Otherwise reply [silent].";
        }
    }

    /** A stalled plan the owner or an adapter asks the planner to repair; the plan keeps its id and completed work. */
    record Replan(long planId, String reason) implements BrainEvent {
        public Replan {
            if (planId <= 0) throw new IllegalArgumentException("a replan needs a plan id");
            reason = reason == null ? "" : reason.strip();
            if (reason.length() > 200) reason = reason.substring(0, 200);
        }

        @Override
        public String toPromptLine() {
            return "[event] replan stalled plan #" + planId + (reason.isBlank() ? "" : ": " + reason)
                    + ". Keep the plan's completed work and repair only what remains.";
        }
    }

    /**
     * @param referent what the speaker pointed at when the line was accepted, or empty when nothing was captured
     */
    record PlayerSaid(
            UUID playerUuid,
            String playerName,
            String text,
            Source source,
            Audience audience,
            Optional<UtteranceReferent> referent,
            LiveVoiceTurn liveVoice)
            implements BrainEvent {
        public PlayerSaid {
            audience = audience == null ? AudienceOrigin.of(source == Source.VOICE) : audience;
            referent = referent == null ? Optional.empty() : referent;
        }

        /** Keeps the historical constructors working: typed chat is public and voice is private. */
        public PlayerSaid(UUID playerUuid, String playerName, String text, Source source) {
            this(
                    playerUuid,
                    playerName,
                    text,
                    source,
                    AudienceOrigin.of(source == Source.VOICE),
                    Optional.empty(),
                    null);
        }

        public PlayerSaid(UUID playerUuid, String playerName, String text, Source source, Audience audience) {
            this(playerUuid, playerName, text, source, audience, Optional.empty(), null);
        }

        public PlayerSaid(
                UUID playerUuid,
                String playerName,
                String text,
                Source source,
                Audience audience,
                Optional<UtteranceReferent> referent) {
            this(playerUuid, playerName, text, source, audience, referent, null);
        }

        public PlayerSaid(
                UUID playerUuid,
                String playerName,
                String text,
                Source source,
                Audience audience,
                UtteranceReferent referent) {
            this(playerUuid, playerName, text, source, audience, Optional.ofNullable(referent), null);
        }

        @Override
        public String toPromptLine() {
            String who = source == Source.VOICE ? playerName + ", by voice" : playerName;
            return "[" + who + "]: " + text;
        }

        @Override
        public String toPromptLine(AccessLevel speaker) {
            String who = playerName + " (" + speaker.label() + ")" + (source == Source.VOICE ? ", by voice" : "");
            return "[" + who + "]: " + text;
        }
    }

    /** A settled local note goes only to its original principal's history and never opens a model turn. */
    sealed interface LocalNote extends BrainEvent {
        UUID principal();

        AccessLevel access();
    }

    /** A native order acknowledged at dispatch, waiting for its place in the principal's conversation. */
    record LocalExchange(PlayerSaid order, AccessLevel access, String reply) implements LocalNote {
        @Override
        public UUID principal() {
            return order.playerUuid();
        }

        @Override
        public String toPromptLine() {
            return order.toPromptLine();
        }
    }

    record LocalOutcome(UUID principal, AccessLevel access, String tool, TaskDisposition disposition, String detail)
            implements LocalNote {
        @Override
        public String toPromptLine() {
            return "[event] The local " + tool + " order " + disposition.promptVerb() + withExtra(detail);
        }
    }

    /** @param extra verified facts and diagnosis appended to the line, or empty */
    record TaskFinished(
            int taskId,
            long planId,
            long goalId,
            String toolName,
            TaskDisposition disposition,
            String summary,
            String extra,
            Optional<TaskWorkResult> workResult)
            implements BrainEvent {
        public TaskFinished {
            disposition = disposition == null ? TaskDisposition.FAILED : disposition;
            workResult = workResult == null ? Optional.empty() : workResult;
        }

        public TaskFinished(
                int taskId,
                long planId,
                long goalId,
                String toolName,
                boolean success,
                String summary,
                String extra,
                Optional<TaskWorkResult> workResult) {
            this(
                    taskId,
                    planId,
                    goalId,
                    toolName,
                    success ? TaskDisposition.SUCCESS : TaskDisposition.FAILED,
                    summary,
                    extra,
                    workResult);
        }

        public TaskFinished(
                int taskId, long planId, long goalId, String toolName, boolean success, String summary, String extra) {
            this(taskId, planId, goalId, toolName, success, summary, extra, Optional.empty());
        }

        public TaskFinished(int taskId, String toolName, boolean success, String summary, String extra) {
            this(taskId, 0, 0, toolName, success, summary, extra, Optional.empty());
        }

        public TaskFinished(int taskId, String toolName, boolean success, String summary) {
            this(taskId, 0, 0, toolName, success, summary, "", Optional.empty());
        }

        public boolean success() {
            return disposition == TaskDisposition.SUCCESS;
        }

        @Override
        public String toPromptLine() {
            // The correlation is what lets the next turn connect this result to the goal it was meant to prove.
            String about =
                    (planId > 0 ? " (plan #" + planId + ")" : "") + (goalId > 0 ? " (goal #" + goalId + ")" : "");
            return "[event] task #" + taskId + " " + toolName + " " + disposition.promptVerb() + ": " + summary
                    + about + withExtra(extra)
                    + workResult.map(result -> " " + result.compact()).orElse("");
        }
    }

    record TaskCancelled(int taskId, String toolName, String reason) implements BrainEvent {
        @Override
        public String toPromptLine() {
            return "[event] task #" + taskId + " " + toolName + " cancelled: " + reason;
        }
    }

    record PlanFinished(
            long planId,
            String goal,
            TaskDisposition disposition,
            String summary,
            String extra,
            Optional<TaskWorkResult> workResult)
            implements BrainEvent {
        public PlanFinished(long planId, String goal, boolean success, String summary) {
            this(planId, goal, success ? TaskDisposition.SUCCESS : TaskDisposition.FAILED, summary, "");
        }

        public PlanFinished(long planId, String goal, boolean success, String summary, String extra) {
            this(planId, goal, success ? TaskDisposition.SUCCESS : TaskDisposition.FAILED, summary, extra);
        }

        public PlanFinished(long planId, String goal, TaskDisposition disposition, String summary) {
            this(planId, goal, disposition, summary, "");
        }

        public PlanFinished(long planId, String goal, TaskDisposition disposition, String summary, String extra) {
            this(planId, goal, disposition, summary, extra, Optional.empty());
        }

        public PlanFinished {
            disposition = disposition == null ? TaskDisposition.FAILED : disposition;
            extra = extra == null ? "" : extra;
            workResult = workResult == null ? Optional.empty() : workResult;
        }

        public boolean success() {
            return disposition == TaskDisposition.SUCCESS;
        }

        @Override
        public String toPromptLine() {
            return "[event] plan #" + planId + " " + goal + " " + disposition.promptVerb() + ": " + summary
                    + withExtra(extra)
                    + workResult.map(result -> " " + result.compact()).orElse("");
        }
    }

    record PlanBlocked(
            long planId,
            String goal,
            long jobId,
            String toolName,
            String reason,
            int remaining,
            boolean remainingExact,
            String extra,
            Optional<TaskWorkResult> workResult,
            boolean reportOnly)
            implements BrainEvent {
        public PlanBlocked(
                long planId,
                String goal,
                long jobId,
                String toolName,
                String reason,
                int remaining,
                boolean remainingExact,
                String extra,
                Optional<TaskWorkResult> workResult) {
            this(planId, goal, jobId, toolName, reason, remaining, remainingExact, extra, workResult, false);
        }

        public PlanBlocked(long planId, String goal, long jobId, String toolName, String reason, int remaining) {
            this(planId, goal, jobId, toolName, reason, remaining, true, "");
        }

        public PlanBlocked(
                long planId, String goal, long jobId, String toolName, String reason, int remaining, String extra) {
            this(planId, goal, jobId, toolName, reason, remaining, true, extra);
        }

        public PlanBlocked(
                long planId,
                String goal,
                long jobId,
                String toolName,
                String reason,
                int remaining,
                boolean remainingExact,
                String extra) {
            this(planId, goal, jobId, toolName, reason, remaining, remainingExact, extra, Optional.empty());
        }

        public PlanBlocked {
            extra = extra == null ? "" : extra;
            workResult = workResult == null ? Optional.empty() : workResult;
        }

        /** The same blocker, carrying what the failed step measured before it stopped. */
        public PlanBlocked withWorkResult(Optional<TaskWorkResult> result) {
            return new PlanBlocked(
                    planId,
                    goal,
                    jobId,
                    toolName,
                    reason,
                    remaining,
                    remainingExact,
                    extra,
                    result == null ? Optional.empty() : result,
                    reportOnly);
        }

        @Override
        public String toPromptLine() {
            return "[event] plan #" + planId + (reportOnly ? " is waiting at job #" : " needs a decision at job #")
                    + jobId + " (" + toolName
                    + "): " + reason + "; "
                    + dev.friendai.execution.queue.QueueText.remainingSteps(remaining, remainingExact)
                    + (reportOnly ? "." : ". Use queue_edit to repair the plan.")
                    + withExtra(extra)
                    + workResult.map(work -> " " + work.compact()).orElse("");
        }
    }

    /** An owner-only report that needs wording but cannot start work. A reminder is only valid while the wait lasts. */
    record BlockerNotice(String diagnostic, String reason, java.util.function.BooleanSupplier stillWaiting)
            implements BrainEvent {
        public BlockerNotice(String diagnostic, String reason) {
            this(diagnostic, reason, null);
        }

        public boolean current() {
            return stillWaiting == null || stillWaiting.getAsBoolean();
        }

        @Override
        public String toPromptLine() {
            String request = stillWaiting == null
                    ? "Explain the blocker in one short, friendly line in your persona's reply language."
                    : "Gently remind your owner once, in fresh wording, that you still need their help deciding.";
            return diagnostic + "\n" + request
                    + " Use simple words. Ask one specific question if a decision is needed."
                    + " Keep all plan and job numbers, tool names, and raw diagnostics out of the reply.";
        }
    }

    /** The queue is idle but the goal is not finished: a nudge to continue or to say what blocks it. */
    record GoalTick(long goalId, String goal, java.util.List<String> unmet) implements BrainEvent {
        public GoalTick(String goal, java.util.List<String> unmet) {
            this(0, goal, unmet);
        }

        public GoalTick {
            unmet = java.util.List.copyOf(unmet);
        }

        @Override
        public String toPromptLine() {
            String state = unmet.isEmpty()
                    ? "nothing is confirmed missing, check whether it is done"
                    : "unmet: " + String.join("; ", unmet);
            return "[event] goal \"" + goal + "\" is not finished; " + state
                    + "; the queue is idle. Continue it or say what blocks you.";
        }
    }

    /** An autonomous companion with nothing to do: it may ask its owner what is next, but must not act on its own. */
    record IdleNudge() implements BrainEvent {
        @Override
        public String toPromptLine() {
            return "[event] you have no goal and nothing queued. If something useful comes to mind, ask your owner "
                    + "one short question about what to do next; do not start any work without an answer, and if "
                    + "there is nothing worth asking reply exactly [silent].";
        }
    }

    /**
     * Free time: the companion may choose its own next activity. The director answers with one
     * {@code choose_activity} call; the planner then turns the choice into a low-priority plan.
     *
     * @param agenda the needs, most urgent first, already rendered as lines
     * @param ladder the development line
     * @param recent the last shifts, newest first
     * @param wish the owner's hint, or empty
     */
    record FreeTimeShift(
            java.util.List<String> agenda,
            String ladder,
            java.util.List<String> recent,
            java.util.List<String> lessons,
            String wish)
            implements BrainEvent {
        public FreeTimeShift {
            agenda = java.util.List.copyOf(agenda);
            recent = java.util.List.copyOf(recent);
            lessons = java.util.List.copyOf(lessons);
            ladder = ladder == null ? "" : ladder;
            wish = wish == null ? "" : wish;
        }

        @Override
        public String toPromptLine() {
            StringBuilder sb = new StringBuilder("[event] free time: you decide what to do next. Act like a survival "
                    + "player working for the base: keep yourself safe and fed, improve your gear, bring loot home.");
            sb.append("\nAgenda:");
            agenda.forEach(line -> sb.append('\n').append(line));
            if (!ladder.isBlank()) {
                sb.append('\n').append(ladder);
            }
            section(sb, "Recent shifts:", recent);
            section(sb, "Lessons:", lessons);
            if (!wish.isBlank()) {
                sb.append("\nYour owner's wish: ").append(wish);
            }
            sb.append("\nCall choose_activity exactly once with one concrete activity and the agenda need it serves, "
                    + "or reply exactly [silent] if nothing is worth doing.");
            sb.append("\nFree time happens on its own: the owner is not a destination. Never walk to them, and do "
                    + "not put approaching or following the owner into the plan.");
            return sb.toString();
        }

        private static void section(StringBuilder sb, String title, java.util.List<String> lines) {
            if (!lines.isEmpty()) {
                sb.append('\n').append(title);
                lines.forEach(line -> sb.append("\n- ").append(line));
            }
        }
    }

    /**
     * An unprompted line the companion may say: what happened, a topic of its own, or both, with no tools and at most
     * one question. The owner can switch ambient speech off; a refusal is a switch, never a prompt hint. A coaching
     * opening is the guide's periodic look at the owner's progress: it carries no happenings and no topic, may stay
     * silent, and is answered by the profile the server chose for coaching.
     */
    record SocialOpening(
            Urgency urgency,
            java.util.List<String> happenings,
            String topic,
            boolean mayAsk,
            String language,
            String fallback,
            boolean advancement,
            boolean coach)
            implements BrainEvent {
        public enum Urgency {
            DANGER,
            HIGH,
            ORDINARY
        }

        public SocialOpening(Urgency urgency, java.util.List<String> happenings, String topic, boolean mayAsk) {
            this(urgency, happenings, topic, mayAsk, "", "", false);
        }

        public SocialOpening(
                Urgency urgency,
                java.util.List<String> happenings,
                String topic,
                boolean mayAsk,
                String language,
                String fallback,
                boolean advancement) {
            this(urgency, happenings, topic, mayAsk, language, fallback, advancement, false);
        }

        /** The guide's periodic look at the owner's progress; there is no canned fallback line. */
        public static SocialOpening coaching(String language, boolean mayAsk) {
            return new SocialOpening(Urgency.ORDINARY, java.util.List.of(), "", mayAsk, language, "", false, true);
        }

        public SocialOpening {
            happenings = happenings == null ? java.util.List.of() : java.util.List.copyOf(happenings);
            topic = topic == null ? "" : topic;
        }

        @Override
        public String toPromptLine() {
            if (coach) {
                return "[event] coach: you are also your owner's guide in this game. From their backpack and progress"
                        + " lines in the perception, and from any coaching instruction skill you have, work out which"
                        + " step of the beginner route they are on and the one next thing worth doing together. Say"
                        + " one short, friendly line that invites them to it, with at most one simple English phrase"
                        + " for them to try, or reply exactly [silent] if nothing is worth saying now. No tools, no"
                        + " task, no coordinates, never repeat yourself, and never invent progress they have not made."
                        + (mayAsk ? "" : " Do not ask a question this time.");
            }
            StringBuilder line =
                    new StringBuilder("[event] social: say one short line to your owner, or reply exactly [silent]."
                            + " No tools, no task, no coordinates, never repeat yourself."
                            + " Ground your line in current perception, the observed facts below, or what the owner"
                            + " actually told you. Never invent a shared memory, danger or activity.");
            if (urgency == Urgency.DANGER) {
                line.append(" Give only a brief, practical safety warning about the observed danger.");
            } else if (advancement) {
                line.append(
                        " Celebrate the specific advancement and suggest one small next step without promising work.");
            }
            if (!happenings.isEmpty()) {
                line.append(" Happenings: ").append(String.join("; ", happenings));
            }
            if (!topic.isBlank()) {
                line.append(" Optional owner-reported topic: ").append(topic.strip());
            }
            if (!mayAsk) {
                line.append(" Do not ask a question this time.");
            }
            return line.toString();
        }
    }

    /** An unsolicited execution status, useful as context for the owner but not as a reason to start a turn. */
    record RoutineNotice(String text) implements BrainEvent {
        private static final int MAX_CHARS = 400;

        public RoutineNotice {
            text = text == null ? "" : text.strip();
            if (text.length() > MAX_CHARS) text = text.substring(0, MAX_CHARS);
        }

        @Override
        public String toPromptLine() {
            return "[recent game update] " + text;
        }
    }

    /** A world observation or a report that may require the companion to intervene. Belongs to the owner. */
    record WorldNotice(String text, boolean requiresTools) implements BrainEvent {
        public WorldNotice(String text) {
            this(text, false);
        }

        @Override
        public String toPromptLine() {
            return "[event] " + text;
        }
    }
}
