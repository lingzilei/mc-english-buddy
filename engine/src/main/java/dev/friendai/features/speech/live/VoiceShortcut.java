package dev.friendai.features.speech.live;

/**
 * Arbitrates one existing key binding before it can acquire the microphone through either path. Only the key can open
 * or close live voice from inside the world; a screen or a lost window focus never closes it.
 */
public final class VoiceShortcut {
    // A short tap is deliberately well below FriendAI's minimum transcribable local clip (300 ms).
    private static final long TAP_LIMIT_MS = 220;
    private static final long SECOND_PRESS_WINDOW_MS = 340;

    public enum Action {
        NONE,
        START_LOCAL,
        FINISH_LOCAL,
        DISCARD_LOCAL,
        DISCARD_LOCAL_AND_OPEN_LIVE,
        CLOSE_LIVE,
        CLOSE_LIVE_AND_START_LOCAL
    }

    /** Where the player is, as far as the shortcut is concerned. */
    public enum Scene {
        /** Not in a world this voice can serve: live voice ends here. */
        NO_WORLD,
        /** In the world, but a screen is open (inventory, bed, death, pause) or the window lost focus. */
        INTERRUPTED,
        /** In the world with no screen and the window in front: the only scene where the key does anything. */
        PLAYING;

        public static Scene of(boolean inWorld, boolean screenOpen, boolean windowActive) {
            if (!inWorld) return NO_WORLD;
            return screenOpen || !windowActive ? INTERRUPTED : PLAYING;
        }

        /** True through any screen or lost focus: live voice keeps taking delegated orders until the world is left. */
        public boolean inWorld() {
            return this != NO_WORLD;
        }
    }

    private boolean previousDown;
    private boolean waitForRelease;
    private boolean secondPress;
    private boolean localStarted;
    private long pressedAt;
    private Long firstTapReleased;

    /** Runs on the client tick. The caller supplies a monotonic clock and owns actual audio resources. */
    public Action tick(boolean down, Scene scene, boolean live, long nowMs) {
        if (scene != Scene.PLAYING) {
            boolean cancelLocal = localStarted;
            reset(down);
            // A held key or a first tap must not carry over into the next scene, but live voice outlives any screen.
            if (scene == Scene.NO_WORLD && live) return Action.CLOSE_LIVE;
            return cancelLocal ? Action.DISCARD_LOCAL : Action.NONE;
        }
        if (waitForRelease) {
            waitForRelease = down;
            return Action.NONE;
        }
        if (down == previousDown) {
            if (down && live && !localStarted && nowMs - pressedAt > TAP_LIMIT_MS) {
                firstTapReleased = null;
                localStarted = true;
                return Action.CLOSE_LIVE_AND_START_LOCAL;
            }
            return Action.NONE;
        }
        previousDown = down;
        return down ? press(live, nowMs) : release(live, nowMs);
    }

    public void reset(boolean keyStillHeld) {
        previousDown = false;
        waitForRelease = keyStillHeld;
        secondPress = false;
        localStarted = false;
        firstTapReleased = null;
    }

    private Action press(boolean live, long nowMs) {
        pressedAt = nowMs;
        secondPress = firstTapReleased != null && nowMs - firstTapReleased <= SECOND_PRESS_WINDOW_MS;
        firstTapReleased = null;
        if (live) return Action.NONE;
        localStarted = true;
        return Action.START_LOCAL;
    }

    private Action release(boolean live, long nowMs) {
        boolean recorded = localStarted;
        localStarted = false;
        if (nowMs - pressedAt > TAP_LIMIT_MS) {
            return recorded ? Action.FINISH_LOCAL : Action.NONE;
        }
        if (secondPress) {
            secondPress = false;
            if (live) return Action.CLOSE_LIVE;
            return Action.DISCARD_LOCAL_AND_OPEN_LIVE;
        }
        firstTapReleased = nowMs;
        return recorded ? Action.DISCARD_LOCAL : Action.NONE;
    }
}
