package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SpeechCaptionTest {
    @AfterEach
    void reset() {
        SpeechCaption.clear();
    }

    @Test
    void aSpokenLineStaysWhilePlayingAndFadesAfterTheLinger() {
        long token = SpeechCaption.show(" Good job, Dots! ", 1_000);
        assertEquals("Good job, Dots!", SpeechCaption.visible(5_000).text());
        SpeechCaption.finish(token, 6_000);
        assertEquals("Good job, Dots!", SpeechCaption.visible(6_000 + SpeechCaption.LINGER_MILLIS - 1).text());
        assertNull(SpeechCaption.visible(6_000 + SpeechCaption.LINGER_MILLIS));
    }

    @Test
    void anOlderLineFinishingDoesNotHideTheNewerOne() {
        long older = SpeechCaption.show("first", 0);
        SpeechCaption.show("second", 100);
        SpeechCaption.finish(older, 200);
        assertEquals("second", SpeechCaption.visible(60_000).text());
    }

    @Test
    void blankLinesShowNothing() {
        SpeechCaption.show("  ", 0);
        assertNull(SpeechCaption.visible(10));
    }
}
