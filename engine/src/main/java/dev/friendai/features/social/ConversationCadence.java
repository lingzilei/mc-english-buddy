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

    private final ArrayDeque<Long> attempts = new ArrayDeque<>();
    private final Map<Kind, Long> kinds = new EnumMap<>(Kind.class);
    private long lastAttempt = -HOUR_TICKS;
    private long lastSpeech = -HOUR_TICKS;
    private long lastWork = -HOUR_TICKS;
    private long idleFrom = -1;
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
                    && tick - Math.max(idleFrom, lastAttempt) >= gap;
        }
        int newsGap = switch (frequency) {
            case QUIET -> gap;
            case NORMAL -> 1_800;
            case CHATTY -> NEWS_GAP_TICKS;
        };
        return tick - lastAttempt >= (danger(kind) ? DANGER_GAP_TICKS : newsGap)
                && tick - kinds.getOrDefault(kind, -(long) HOUR_TICKS) >= cooldown(kind);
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
