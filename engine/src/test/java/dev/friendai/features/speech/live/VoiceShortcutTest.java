package dev.friendai.features.speech.live;

import static dev.friendai.features.speech.live.VoiceShortcut.Action.CLOSE_LIVE;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.CLOSE_LIVE_AND_START_LOCAL;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.DISCARD_LOCAL;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.DISCARD_LOCAL_AND_OPEN_LIVE;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.FINISH_LOCAL;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.NONE;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.START_LOCAL;
import static dev.friendai.features.speech.live.VoiceShortcut.Scene.INTERRUPTED;
import static dev.friendai.features.speech.live.VoiceShortcut.Scene.NO_WORLD;
import static dev.friendai.features.speech.live.VoiceShortcut.Scene.PLAYING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class VoiceShortcutTest {
    private final VoiceShortcut shortcut = new VoiceShortcut();

    @Test
    void pressBeginsLocalImmediatelyAndReleaseSubmitsOneUtterance() {
        assertEquals(START_LOCAL, shortcut.tick(true, PLAYING, false, 1000));
        assertEquals(NONE, shortcut.tick(true, PLAYING, false, 1600));
        assertEquals(FINISH_LOCAL, shortcut.tick(false, PLAYING, false, 1700));
    }

    @Test
    void doubleTapDiscardsBothShortLocalClipsAndOpensOneLiveSession() {
        assertEquals(START_LOCAL, shortcut.tick(true, PLAYING, false, 1000));
        assertEquals(DISCARD_LOCAL, shortcut.tick(false, PLAYING, false, 1080));
        assertEquals(START_LOCAL, shortcut.tick(true, PLAYING, false, 1290));
        assertEquals(DISCARD_LOCAL_AND_OPEN_LIVE, shortcut.tick(false, PLAYING, false, 1360));
        assertEquals(NONE, shortcut.tick(false, PLAYING, true, 1400));
    }

    @Test
    void aSlowSecondTapNeverStartsLive() {
        assertEquals(START_LOCAL, shortcut.tick(true, PLAYING, false, -800));
        assertEquals(DISCARD_LOCAL, shortcut.tick(false, PLAYING, false, -710));
        assertEquals(START_LOCAL, shortcut.tick(true, PLAYING, false, -300));
        assertEquals(DISCARD_LOCAL, shortcut.tick(false, PLAYING, false, -230));
    }

    @Test
    void holdAfterAShortTapStaysLocal() {
        assertEquals(START_LOCAL, shortcut.tick(true, PLAYING, false, 1000));
        assertEquals(DISCARD_LOCAL, shortcut.tick(false, PLAYING, false, 1080));
        assertEquals(START_LOCAL, shortcut.tick(true, PLAYING, false, 1240));
        assertEquals(FINISH_LOCAL, shortcut.tick(false, PLAYING, false, 2000));
    }

    @Test
    void liveOnlyClosesOnSecondTapReleaseOrOnALocalHold() {
        assertEquals(NONE, shortcut.tick(true, PLAYING, true, 1000));
        assertEquals(NONE, shortcut.tick(false, PLAYING, true, 1110));
        assertEquals(NONE, shortcut.tick(true, PLAYING, true, 1280));
        assertEquals(CLOSE_LIVE, shortcut.tick(false, PLAYING, true, 1350));
        assertEquals(NONE, shortcut.tick(true, PLAYING, true, 2300));
        assertEquals(CLOSE_LIVE_AND_START_LOCAL, shortcut.tick(true, PLAYING, true, 2550));
        assertEquals(NONE, shortcut.tick(true, PLAYING, false, 2560));
        assertEquals(FINISH_LOCAL, shortcut.tick(false, PLAYING, false, 3000));
    }

    // A pause leaves live voice open. A key still held when play resumes is not a new press, and the next hold still
    // switches to local capture.
    @Test
    void pauseKeepsLiveOpenAndAKeyStillHeldAfterItIsNotANewPress() {
        assertEquals(NONE, shortcut.tick(true, PLAYING, true, 1000));
        assertEquals(NONE, shortcut.tick(true, INTERRUPTED, true, 1040));
        assertEquals(NONE, shortcut.tick(true, PLAYING, true, 1080));
        assertEquals(NONE, shortcut.tick(false, PLAYING, true, 1090));
        assertEquals(NONE, shortcut.tick(true, PLAYING, true, 1250));
        assertEquals(CLOSE_LIVE_AND_START_LOCAL, shortcut.tick(true, PLAYING, true, 1500));
    }

    @Test
    void aScreenOrLostFocusNeverClosesLiveHoweverLongItLasts() {
        assertEquals(NONE, shortcut.tick(false, PLAYING, true, 1000));
        for (long now = 1040; now < 60_000; now += 50) {
            assertEquals(NONE, shortcut.tick(false, INTERRUPTED, true, now), "interrupted at " + now);
        }
        assertEquals(NONE, shortcut.tick(false, PLAYING, true, 60_000));
    }

    @Test
    void aKeyPressedInAScreenNeitherOpensNorClosesLiveAndTheDoubleTapWorksAfterwards() {
        // Two quick taps inside a screen with live open: they must not close it.
        assertEquals(NONE, shortcut.tick(true, INTERRUPTED, true, 1000));
        assertEquals(NONE, shortcut.tick(false, INTERRUPTED, true, 1080));
        assertEquals(NONE, shortcut.tick(true, INTERRUPTED, true, 1200));
        assertEquals(NONE, shortcut.tick(false, INTERRUPTED, true, 1280));
        // Back in the game the first tap of a double tap starts from nothing, and the second one closes live.
        assertEquals(NONE, shortcut.tick(true, PLAYING, true, 1400));
        assertEquals(NONE, shortcut.tick(false, PLAYING, true, 1480));
        assertEquals(NONE, shortcut.tick(true, PLAYING, true, 1600));
        assertEquals(CLOSE_LIVE, shortcut.tick(false, PLAYING, true, 1680));
    }

    @Test
    void aTapMadeBeforeAScreenDoesNotPairWithOneMadeAfterIt() {
        assertEquals(NONE, shortcut.tick(true, PLAYING, true, 1000));
        assertEquals(NONE, shortcut.tick(false, PLAYING, true, 1080));
        assertEquals(NONE, shortcut.tick(false, INTERRUPTED, true, 1100));
        assertEquals(NONE, shortcut.tick(true, PLAYING, true, 1200));
        assertEquals(NONE, shortcut.tick(false, PLAYING, true, 1280));
    }

    @Test
    void leavingTheWorldClosesLiveAndAKeyStillHeldIsNotANewPress() {
        assertEquals(NONE, shortcut.tick(true, PLAYING, true, 1000));
        assertEquals(CLOSE_LIVE, shortcut.tick(true, NO_WORLD, true, 1040));
        assertEquals(NONE, shortcut.tick(true, PLAYING, false, 1080));
        assertEquals(NONE, shortcut.tick(false, PLAYING, false, 1090));
        assertEquals(START_LOCAL, shortcut.tick(true, PLAYING, false, 1250));
    }

    @Test
    void liveCannotBeOpenedFromAScreenOrWithoutFocusOrOutsideAWorld() {
        for (var scene : new VoiceShortcut.Scene[] {INTERRUPTED, NO_WORLD}) {
            assertEquals(NONE, shortcut.tick(true, scene, false, 1000), scene + " first press");
            assertEquals(NONE, shortcut.tick(false, scene, false, 1080), scene + " first release");
            assertEquals(NONE, shortcut.tick(true, scene, false, 1200), scene + " second press");
            assertEquals(NONE, shortcut.tick(false, scene, false, 1280), scene + " second release");
        }
        // Nothing carried into the game: the first tap there is only a first tap.
        assertEquals(START_LOCAL, shortcut.tick(true, PLAYING, false, 1400));
        assertEquals(DISCARD_LOCAL, shortcut.tick(false, PLAYING, false, 1480));
    }

    @Test
    void anInterruptionDiscardsInFlightLocalAudioAndTheFirstTapDoesNotCrossWorlds() {
        assertEquals(START_LOCAL, shortcut.tick(true, PLAYING, false, 1000));
        assertEquals(DISCARD_LOCAL, shortcut.tick(false, PLAYING, false, 1050));
        assertEquals(NONE, shortcut.tick(false, INTERRUPTED, false, 1080));
        assertEquals(START_LOCAL, shortcut.tick(true, PLAYING, false, 1200));
        assertEquals(DISCARD_LOCAL, shortcut.tick(true, INTERRUPTED, false, 1230));
        assertEquals(NONE, shortcut.tick(false, PLAYING, false, 1290));
    }

    @Test
    void sceneFollowsTheWorldTheScreenAndTheWindowFocus() {
        assertEquals(PLAYING, VoiceShortcut.Scene.of(true, false, true));
        assertEquals(INTERRUPTED, VoiceShortcut.Scene.of(true, true, true));
        assertEquals(INTERRUPTED, VoiceShortcut.Scene.of(true, false, false));
        assertEquals(INTERRUPTED, VoiceShortcut.Scene.of(true, true, false));
        assertEquals(NO_WORLD, VoiceShortcut.Scene.of(false, false, true));
        assertEquals(NO_WORLD, VoiceShortcut.Scene.of(false, true, false));
    }

    @Test
    void liveKeepsServingTheGameInEveryScreenButNotOutsideTheWorld() {
        assertTrue(PLAYING.inWorld());
        assertTrue(VoiceShortcut.Scene.of(true, true, true).inWorld());
        assertTrue(VoiceShortcut.Scene.of(true, false, false).inWorld());
        assertFalse(NO_WORLD.inWorld());
    }
}
