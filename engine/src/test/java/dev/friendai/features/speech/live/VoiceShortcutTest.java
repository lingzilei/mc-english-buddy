package dev.friendai.features.speech.live;

import static dev.friendai.features.speech.live.VoiceShortcut.Action.CLOSE_LIVE;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.CLOSE_LIVE_AND_START_LOCAL;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.DISCARD_LOCAL;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.DISCARD_LOCAL_AND_OPEN_LIVE;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.FINISH_LOCAL;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.NONE;
import static dev.friendai.features.speech.live.VoiceShortcut.Action.START_LOCAL;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class VoiceShortcutTest {
    private final VoiceShortcut shortcut = new VoiceShortcut();

    @Test
    void pressBeginsLocalImmediatelyAndReleaseSubmitsOneUtterance() {
        assertEquals(START_LOCAL, shortcut.tick(true, true, false, 1000));
        assertEquals(NONE, shortcut.tick(true, true, false, 1600));
        assertEquals(FINISH_LOCAL, shortcut.tick(false, true, false, 1700));
    }

    @Test
    void doubleTapDiscardsBothShortLocalClipsAndOpensOneLiveSession() {
        assertEquals(START_LOCAL, shortcut.tick(true, true, false, 1000));
        assertEquals(DISCARD_LOCAL, shortcut.tick(false, true, false, 1080));
        assertEquals(START_LOCAL, shortcut.tick(true, true, false, 1290));
        assertEquals(DISCARD_LOCAL_AND_OPEN_LIVE, shortcut.tick(false, true, false, 1360));
        assertEquals(NONE, shortcut.tick(false, true, true, 1400));
    }

    @Test
    void aSlowSecondTapNeverStartsLive() {
        assertEquals(START_LOCAL, shortcut.tick(true, true, false, -800));
        assertEquals(DISCARD_LOCAL, shortcut.tick(false, true, false, -710));
        assertEquals(START_LOCAL, shortcut.tick(true, true, false, -300));
        assertEquals(DISCARD_LOCAL, shortcut.tick(false, true, false, -230));
    }

    @Test
    void holdAfterAShortTapStaysLocal() {
        assertEquals(START_LOCAL, shortcut.tick(true, true, false, 1000));
        assertEquals(DISCARD_LOCAL, shortcut.tick(false, true, false, 1080));
        assertEquals(START_LOCAL, shortcut.tick(true, true, false, 1240));
        assertEquals(FINISH_LOCAL, shortcut.tick(false, true, false, 2000));
    }

    @Test
    void liveOnlyClosesOnSecondTapReleaseOrOnALocalHold() {
        assertEquals(NONE, shortcut.tick(true, true, true, 1000));
        assertEquals(NONE, shortcut.tick(false, true, true, 1110));
        assertEquals(NONE, shortcut.tick(true, true, true, 1280));
        assertEquals(CLOSE_LIVE, shortcut.tick(false, true, true, 1350));
        assertEquals(NONE, shortcut.tick(true, true, true, 2300));
        assertEquals(CLOSE_LIVE_AND_START_LOCAL, shortcut.tick(true, true, true, 2550));
        assertEquals(NONE, shortcut.tick(true, true, false, 2560));
        assertEquals(FINISH_LOCAL, shortcut.tick(false, true, false, 3000));
    }

    @Test
    void pauseClosesLiveAndDoesNotReopenWhenAKeyIsStillHeld() {
        assertEquals(NONE, shortcut.tick(true, true, true, 1000));
        assertEquals(CLOSE_LIVE, shortcut.tick(true, false, true, 1040));
        assertEquals(NONE, shortcut.tick(true, true, false, 1080));
        assertEquals(NONE, shortcut.tick(false, true, false, 1090));
        assertEquals(START_LOCAL, shortcut.tick(true, true, false, 1250));
    }

    @Test
    void pauseDiscardsInFlightLocalAudioAndTheFirstTapDoesNotCrossWorlds() {
        assertEquals(START_LOCAL, shortcut.tick(true, true, false, 1000));
        assertEquals(DISCARD_LOCAL, shortcut.tick(false, true, false, 1050));
        assertEquals(NONE, shortcut.tick(false, false, false, 1080));
        assertEquals(START_LOCAL, shortcut.tick(true, true, false, 1200));
        assertEquals(DISCARD_LOCAL, shortcut.tick(true, false, false, 1230));
        assertEquals(NONE, shortcut.tick(false, true, false, 1290));
    }
}
