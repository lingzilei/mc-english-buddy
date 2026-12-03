package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.friendai.features.speech.tts.SpeechText;
import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.foundation.speech.SpeechUtterance;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MoodModelTest {
    @Test
    void hasExactlyNineteenSpeakingStyles() {
        assertEquals(19, SpeechEmotion.values().length);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            calm | CALM | Speak with a cool, collected, and composed attitude; keep tone, pitch, and prosody uniform.
            friendly | CALM | Speak in a pleasant, inviting, and warm tone that sounds sincere and caring.
            cheerful | PLEASED | Speak in a positive and happy tone.
            excited | PLEASED | Speak in an upbeat and hopeful tone, as if something great is happening and you are happy about it.
            amused | PLEASED | Speak lightly and playfully, with a hint of a smile.
            proud | PLEASED | Speak with warm pride and quiet satisfaction.
            relieved | CALM | Speak with an easing, grateful relief, as if a worry just passed.
            reassuring | CALM | Speak with a sense of caring and understanding, gentle and steady to comfort the listener.
            curious | FOCUSED | Speak with open, interested curiosity, with a slightly rising, inquisitive tone.
            serious | FOCUSED | Speak in a strict and firm tone, stiffer and less relaxed, with a firm cadence.
            surprised | FOCUSED | Speak as if caught off guard, with a quick, wide-eyed reaction.
            determined | COMBAT | Speak with steady resolve and firm confidence, ready to act.
            angry | COMBAT | Speak in an angry and annoyed tone.
            urgent | COMBAT | Speak quickly and tensely, with a clear sense that something needs to be done right now.
            concerned | WORRIED | Speak with worried care, with a slightly lower, hesitant tone.
            fearful | WORRIED | Speak in a scared and nervous tone, with higher pitch, higher vocal energy, and a faster rate.
            sad | DISPLEASED | Speak in a sorrowful tone.
            disappointed | DISPLEASED | Speak in a low, deflated tone, with quiet letdown.
            frustrated | DISPLEASED | Speak in a tense, irritated tone, as if something keeps going wrong.
            """)
    void eachSpeakingStyleHasTheSpecifiedInstructionAndMood(String tag, Mood expected, String instruction) {
        SpeechEmotion emotion = SpeechEmotion.byTag(tag, null);
        assertNotNull(emotion);
        var model = new MoodModel();
        model.speechStarted(emotion);
        assertEquals(expected, model.speakingMood(Mood.CALM));
        assertEquals(Mood.WORRIED, model.speakingMood(Mood.WORRIED));
        assertEquals(Mood.COMBAT, model.speakingMood(Mood.COMBAT));
        model.speechEnded();
        assertNull(model.speakingMood(Mood.FOCUSED));
        assertEquals(instruction, emotion.instructions());
    }

    @Test
    void theMarkFollowsEachPlayingSegmentAndClearsBetweenClips() {
        var model = new MoodModel();
        String text = "What is that, we found diamonds!";
        var sentence = new SpeechUtterance(
                text, List.of(new Cue(0, SpeechEmotion.CURIOUS), new Cue(text.indexOf("we"), SpeechEmotion.EXCITED)));
        var segments = SpeechText.splitByEmotion(sentence);
        assertEquals(2, segments.size());
        var expectedMoods = List.of(Mood.FOCUSED, Mood.PLEASED);
        for (int i = 0; i < segments.size(); i++) {
            model.speechStarted(segments.get(i).emotion());
            assertEquals(expectedMoods.get(i), model.speakingMood(Mood.CALM));
            assertEquals(Mood.COMBAT, model.speakingMood(Mood.COMBAT));
            model.speechEnded();
            assertNull(model.speakingMood(Mood.CALM));
        }
        model.speechStarted(null);
        assertNull(model.speakingMood(Mood.CALM));
    }

    @Test
    void dangerTurnsWorriedAfterItsWindowAndCombatOverridesAtOnce() {
        MoodModel model = new MoodModel();
        for (int tick = 0; tick < MoodModel.DANGER_ENTER_TICKS - 1; tick++) {
            assertEquals(Mood.CALM, model.update(true, false, false, false, false, tick));
        }
        assertEquals(Mood.WORRIED, model.update(true, false, false, false, false, MoodModel.DANGER_ENTER_TICKS - 1));
        assertEquals(Mood.COMBAT, model.update(false, true, true, false, false, 50));
        assertEquals(Mood.FOCUSED, model.update(false, false, true, false, false, 100));
    }

    @Test
    void worryLingersForItsQuietWindowAndThenReleases() {
        MoodModel model = new MoodModel();
        for (int tick = 0; tick < MoodModel.DANGER_ENTER_TICKS; tick++) {
            model.update(true, false, false, false, false, tick);
        }
        int afterDanger = MoodModel.DANGER_ENTER_TICKS;
        for (int tick = afterDanger; tick < afterDanger + MoodModel.DANGER_EXIT_TICKS - 1; tick++) {
            assertEquals(Mood.WORRIED, model.update(false, false, false, false, false, tick));
        }
        assertEquals(
                Mood.CALM, model.update(false, false, false, false, false, afterDanger + MoodModel.DANGER_EXIT_TICKS));
    }

    @Test
    void aFinishedJobPulsesPleasedThenCalms() {
        MoodModel model = new MoodModel();
        assertEquals(Mood.PLEASED, model.update(false, false, false, true, false, 0));
        assertEquals(Mood.PLEASED, model.update(false, false, false, false, false, 10));
        assertEquals(Mood.CALM, model.update(false, false, false, false, false, MoodModel.PULSE_TICKS + 1));
    }

    @Test
    void aFailedJobPulsesDispleasedButWorkWinsAfterward() {
        MoodModel model = new MoodModel();
        assertEquals(Mood.DISPLEASED, model.update(false, false, false, false, true, 0));
        assertEquals(Mood.FOCUSED, model.update(false, false, true, false, false, MoodModel.PULSE_TICKS + 1));
    }

    @Test
    void aDeedPulsesButNeverOverDangerOrCombat() {
        MoodModel calm = new MoodModel();
        assertEquals(Mood.PLEASED, calm.pulse(Mood.PLEASED, 0));
        assertEquals(Mood.PLEASED, calm.update(false, false, false, false, false, 10));
        assertEquals(Mood.CALM, calm.update(false, false, false, false, false, MoodModel.PULSE_TICKS + 1));

        MoodModel fighting = new MoodModel();
        fighting.update(false, true, false, false, false, 0);
        assertEquals(Mood.COMBAT, fighting.pulse(Mood.PLEASED, 0));
    }

    @Test
    void anExplicitCueMovesTheFaceAndAnUnknownOneDoesNot() {
        MoodModel model = new MoodModel();
        assertEquals(Mood.DISPLEASED, model.cue(SpeechCue.of("sorry, my bad"), 0));
        MoodModel quiet = new MoodModel();
        assertEquals(Mood.CALM, quiet.cue(SpeechCue.of("bring me 3 logs"), 0));
    }

    @Test
    void aCueCannotPaintOverWorryAndTheFaceCalmsAfterItsWindow() {
        MoodModel model = new MoodModel();
        for (int tick = 0; tick < MoodModel.DANGER_ENTER_TICKS; tick++) {
            model.update(true, false, false, false, false, tick);
        }
        assertEquals(Mood.WORRIED, model.mood());

        assertEquals(Mood.WORRIED, model.cue(SpeechCue.GREETING, MoodModel.DANGER_ENTER_TICKS));
        assertEquals(Mood.WORRIED, model.mood(), "danger outranks a friendly cue");

        int lastWorriedTick = MoodModel.DANGER_ENTER_TICKS + MoodModel.DANGER_EXIT_TICKS - 2;
        assertEquals(Mood.WORRIED, model.update(false, false, false, false, false, lastWorriedTick));
        assertEquals(Mood.CALM, model.update(false, false, false, false, false, lastWorriedTick + 2));
    }

    @Test
    void theExpressionsAreTheClosedSetTheAccessorAndRendererExpect() {
        assertEquals(
                List.of(Mood.CALM, Mood.FOCUSED, Mood.WORRIED, Mood.PLEASED, Mood.DISPLEASED, Mood.COMBAT),
                List.of(Mood.values()),
                "the synced ordinal and the renderer both depend on this order");
    }
}
