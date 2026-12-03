package dev.friendai.features.social;

import dev.friendai.foundation.social.Happening.Kind;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/** Per-owner pacing for a single proactive turn, bounded even when every model reply is silent. */
public final class ConversationCadence {
    private static final int QUIET_TICKS = 160;
    private static final int WORK_QUIET_TICKS = 200;
    private static final int IDLE_TICKS = 1_200;
    private static final int NEWS_GAP_TICKS = 1_200;
    private static final int DANGER_GAP_TICKS = 300;
    private static final int HOUR_TICKS = 72_000;
    /**
     * Quiet after anyone spoke before a coaching line: 30 s, long enough that the guide never talks over a child who
     * is still answering or over its own previous line, short against the coaching interval.
     */
    static final int COACH_QUIET_TICKS = 600;

    private final ArrayDeque<Long> attempts = new ArrayDeque<>();
    private final ArrayDeque<Long> coachAttempts = new ArrayDeque<>();
    private final Map<Kind, Long> kinds = new EnumMap<>(Kind.class);
    private long lastAttempt = -HOUR_TICKS;
    private long lastSpeech = -HOUR_TICKS;
    private long lastWork = -HOUR_TICKS;
    private long idleFrom = -1;
    private long coachFrom = -1;
    private long lastCoach = -HOUR_TICKS;
    private boolean awaitingAnswer;
    private int speechRevision;
    private double jitter = ThreadLocalRandom.current().nextDouble();

    public void ownerSpoke(long tick) {
        companionSpoke(tick);
        awaitingAnswer = false;
    }

    public void companionSpoke(long tick) {
        lastSpeech = tick;
        speechRevision++;
    }

    public int speechRevision() {
        return speechRevision;
    }

    public void workReported(long tick) {
        lastWork = tick;
    }

    public boolean mayOpenTopic(long tick) {
        return tick - lastWork >= WORK_QUIET_TICKS;
    }

    public boolean mayAskQuestion() {
        return !awaitingAnswer;
    }

    public void questionDelivered() {
        awaitingAnswer = true;
    }

    public boolean maySpeak(ProactiveChatFrequency frequency, long tick, Kind kind, boolean dangerAround) {
        if (idleFrom < 0) idleFrom = tick;
        while (!attempts.isEmpty() && tick - attempts.getFirst() >= HOUR_TICKS) attempts.removeFirst();
        if (!enabled(frequency, kind)
                || tick - lastSpeech < QUIET_TICKS
                || attempts.size() >= frequency.hourlyLimit()
                || (dangerAround && !danger(kind))) return false;
        int gap = interval(frequency);
        if (kind == null) {
            return mayOpenTopic(tick)
                    && tick - lastSpeech >= IDLE_TICKS
                    && tick - Math.max(idleFrom, lastAttempt) >= gap
                    && tick - lastCoach >= NEWS_GAP_TICKS;
        }
        int newsGap = switch (frequency) {
            case QUIET -> gap;
            case NORMAL -> 1_800;
            case CHATTY -> NEWS_GAP_TICKS;
        };
        long since = danger(kind) ? tick - lastAttempt : tick - Math.max(lastAttempt, lastCoach);
        return since >= (danger(kind) ? DANGER_GAP_TICKS : newsGap)
                && tick - kinds.getOrDefault(kind, -(long) HOUR_TICKS) >= cooldown(kind);
    }

    /**
     * Whether the guide may take its periodic look at the owner's progress now. It shares every proactive limit —
     * the hourly cap, the quiet after speech, the gap after any other opening and the danger veto — and adds its own
     * interval and hourly cap, so a coaching line never stacks on news or a warning. A look keeps news and small talk
     * one news gap away but does not restart the small-talk interval, so the two keep their own pace.
     *
     * @param intervalTicks the coaching interval; the first look comes one interval after the owner became available
     * @param maxPerHour the coaching cap per hour; zero switches coaching off
     */
    public boolean mayCoach(
            ProactiveChatFrequency frequency, long tick, int intervalTicks, int maxPerHour, boolean dangerAround) {
        if (coachFrom < 0) coachFrom = tick;
        while (!attempts.isEmpty() && tick - attempts.getFirst() >= HOUR_TICKS) attempts.removeFirst();
        while (!coachAttempts.isEmpty() && tick - coachAttempts.getFirst() >= HOUR_TICKS) coachAttempts.removeFirst();
        return !dangerAround
                && maxPerHour > 0
                && coachAttempts.size() < maxPerHour
                && attempts.size() < frequency.hourlyLimit()
                && tick - lastSpeech >= COACH_QUIET_TICKS
                && mayOpenTopic(tick)
                && tick - lastAttempt >= NEWS_GAP_TICKS
                && tick - Math.max(coachFrom, lastCoach) >= intervalTicks;
    }

    /**
     * A look that was due could not start: it waits one more interval and spends nothing, so small talk, which is
     * only considered while no look is due, is not held back by a guide no model answers.
     */
    public void coachSkipped(long tick) {
        coachFrom = tick;
    }

    /**
     * A due look skipped because nothing changed since a look the guide stayed silent on. It takes that look's place
     * in the pacing (the next look waits a whole interval and news keeps its gap after it) but spends no request, so
     * it counts toward neither hourly cap.
     */
    public void coachPassed(long tick) {
        lastCoach = tick;
    }

    /** A coaching turn started: it counts toward both the coaching cap and the shared proactive cap. */
    public void recordCoach(long tick) {
        attempts.addLast(tick);
        coachAttempts.addLast(tick);
        lastCoach = tick;
    }

    private int interval(ProactiveChatFrequency frequency) {
        int spread = frequency.maxIntervalTicks() - frequency.minIntervalTicks() + 1;
        return frequency.minIntervalTicks() + (int) (spread * jitter);
    }

    public void recordAttempt(long tick, Kind kind) {
        lastAttempt = tick;
        jitter = ThreadLocalRandom.current().nextDouble();
        attempts.addLast(tick);
        if (kind != null) kinds.put(kind, tick);
    }

    public static boolean enabled(ProactiveChatFrequency frequency, Kind kind) {
        if (kind == Kind.IDLE) return frequency == ProactiveChatFrequency.CHATTY;
        if (kind == null || kind == Kind.DUSK || kind == Kind.BIOME || kind == Kind.STRUCTURE)
            return frequency != ProactiveChatFrequency.QUIET;
        return true;
    }

    public static boolean danger(Kind kind) {
        return kind == Kind.LOW_HEALTH;
    }

    private static int cooldown(Kind kind) {
        return switch (kind) {
            case LOW_HEALTH -> 1_800;
            case HUNGER, BIOME, STRUCTURE -> 3_600;
            case IDLE -> 6_000;
            case DUSK -> 12_000;
            default -> NEWS_GAP_TICKS;
        };
    }
}
