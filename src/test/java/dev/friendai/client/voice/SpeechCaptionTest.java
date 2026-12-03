package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.friendai.client.tts.SpeechRuntime;
import dev.friendai.foundation.session.ClientSessionId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SpeechCaptionTest {
    @AfterEach
    void reset() {
        SpeechCaption.clear();
    }

    @Test
    void aSpokenLineStaysWhilePlayingAndFadesAfterTheLinger() {
        SpeechCaption caption = new SpeechCaption(" Good job, Dots! ");
        assertNull(visible(999));
        caption.started();
        assertEquals("Good job, Dots!", visible(1_000).text());
        assertEquals(1f, visible(1_000).alpha());
        assertEquals(1f, visible(5_000).alpha());
        caption.finished(6_000);
        assertEquals(1f, visible(7_250).alpha());
        assertEquals(0.5f, visible(7_375).alpha());
        assertNull(visible(7_500));
    }

    @Test
    void playbackThatNeverStartsLeavesThePreviousLineAlone() {
        SpeechCaption first = new SpeechCaption("First");
        first.started();
        first.finished(2_000);
        SpeechCaption rejected = new SpeechCaption("Device lost before start");
        rejected.finished(2_300);
        assertEquals("First", visible(2_301).text());
        assertNull(visible(3_500));
    }

    @Test
    void anOlderLineFinishingDoesNotHideTheNewerOne() {
        SpeechCaption older = new SpeechCaption("first");
        SpeechCaption newer = new SpeechCaption("second");
        older.started();
        newer.started();
        older.finished(200);
        assertEquals("second", visible(60_000).text());
    }

    @Test
    void stoppingClearsACaptionImmediatelyAndLateCompletionCannotRestoreIt() {
        SpeechCaption stopped = new SpeechCaption("Do not carry this into another world");
        stopped.started();
        SpeechRuntime.stop();
        assertNull(visible(1_001));
        stopped.finished(1_002);
        assertNull(visible(1_002));
    }

    @Test
    void connectingToAnotherWorldClearsThePreviousWorldsCaption() {
        ClientSessionId session = ClientSessionId.create();
        try {
            new SpeechCaption("Previous world").started();
            SpeechRuntime.onConnect(session);
            assertNull(visible(1_001));
        } finally {
            SpeechRuntime.onDisconnect(session);
        }
    }

    @Test
    void theSameSwitchHidesLiveAndLocalCaptions() {
        SpeechCaption local = new SpeechCaption("Local reply");
        local.started();
        assertNull(SpeechCaption.visible(false, null, 1f, 2_000));
        assertNull(SpeechCaption.visible(false, "Live reply", 0.8f, 2_000));
        SpeechCaption.Visible live = SpeechCaption.visible(true, "Live reply", 0.8f, 2_000);
        assertEquals("Live reply", live.text());
        assertEquals(0.8f, live.alpha());
        assertEquals("Local reply", visible(2_000).text());
    }

    @Test
    void blankLinesShowNothing() {
        new SpeechCaption("  ").started();
        assertNull(visible(10));
    }

    private static SpeechCaption.Visible visible(long nowMillis) {
        return SpeechCaption.visible(true, null, 1f, nowMillis);
    }
}
