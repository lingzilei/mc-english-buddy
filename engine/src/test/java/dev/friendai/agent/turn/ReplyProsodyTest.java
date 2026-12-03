package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReplyProsodyTest {
    @Test
    void aTagCarriesAcrossSentencesUntilAnotherTagReplacesIt() {
        var reply = ReplyProsody.parse(
                "<emotion:curious> What is that? Keep back. <emotion:fearful> A creeper! [苦力怕]", SpeechEmotion.URGENT);
        String text = "What is that? Keep back. A creeper! [苦力怕]";
        assertEquals(text, reply.utterance().text());
        List<Cue> cues = reply.utterance().emotions();
        assertEquals(
                List.of(0, text.indexOf("A creeper")),
                cues.stream().map(Cue::offset).toList());
        assertEquals(
                List.of("CURIOUS", "FEARFUL"),
                cues.stream().map(cue -> cue.emotion().name()).toList());
    }

    @ParameterizedTest
    @CsvSource({
        "playful,AMUSED",
        "worried,CONCERNED",
        "scared,FEARFUL",
        "comforting,REASSURING",
        "thinking,URGENT",
        "tired,URGENT"
    })
    void earlierTagsResolveToTheCurrentStyleOrTheSceneFallback(String tag, String expected) {
        var reply = ReplyProsody.parse("<emotion:" + tag + "> Come here.", SpeechEmotion.URGENT);
        assertEquals("Come here.", reply.utterance().text());
        assertEquals(
                List.of(new Cue(0, SpeechEmotion.valueOf(expected))),
                reply.utterance().emotions());
    }

    @Test
    void aTypedOutcomeProvidesFallbackWithDangerAndRecentLossTakingPriority() {
        var success = new BrainEvent.TaskFinished(1, "mine", true, "Done");
        var failure = new BrainEvent.TaskFinished(2, "deliver", false, "Missing supplies");
        assertEquals(SpeechEmotion.FRIENDLY, ReplyProsody.forEvents(SpeechEmotion.FRIENDLY, List.of()));
        assertEquals(SpeechEmotion.PROUD, ReplyProsody.forEvents(SpeechEmotion.FRIENDLY, List.of(success)));
        assertEquals(
                SpeechEmotion.FRUSTRATED, ReplyProsody.forEvents(SpeechEmotion.FRIENDLY, List.of(success, failure)));
        assertEquals(SpeechEmotion.URGENT, ReplyProsody.forEvents(SpeechEmotion.URGENT, List.of(success)));
        assertEquals(SpeechEmotion.SAD, ReplyProsody.forEvents(SpeechEmotion.SAD, List.of(failure)));
    }
}
