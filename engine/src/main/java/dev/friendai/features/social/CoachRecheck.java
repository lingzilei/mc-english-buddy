package dev.friendai.features.social;

/**
 * Whether the guide's next look would only repeat the last one: the owner's progress is what it was when the guide
 * last looked, and that look ended without a line. Such a look is skipped without a request until the progress
 * changes or the recheck interval has passed, so a child who stays on one step does not cost a paid look every
 * interval. Only a deliberate silent reply starts this delay.
 *
 * @param <P> the owner's progress summary; equal summaries mean nothing changed
 */
public final class CoachRecheck<P> {
    private final P progress;
    private final long askedAt;
    private boolean stayedSilent;

    public CoachRecheck(P progress, long askedAt) {
        this.progress = progress;
        this.askedAt = askedAt;
    }

    /** True when a look at {@code progress} now would repeat a silent look within {@code recheckTicks}. */
    public boolean skip(P progress, long now, long recheckTicks) {
        return stayedSilent && this.progress.equals(progress) && now - askedAt < recheckTicks;
    }

    /** The guide deliberately chose silence. */
    public void stayedSilent() {
        stayedSilent = true;
    }
}
