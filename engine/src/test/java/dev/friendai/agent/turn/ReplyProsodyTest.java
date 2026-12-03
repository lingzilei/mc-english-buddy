package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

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

    @ParameterizedTest
    @ValueSource(
            strings = {
                "<EMOTION:SaD>",
                "< emotion : sad >",
                "<emotion=sad>",
                "[emotion:sad]",
                "＜emotion:sad＞",
                "［　EmOtIoN　＝　SAD　］",
                "【emotion:sad】"
            })
    void alternateTagFormatsSetTheSameEmotion(String tag) {
        var reply = ReplyProsody.parse(tag + " It fell. [熔炉]", SpeechEmotion.URGENT);
        assertEquals("It fell. [熔炉]", reply.utterance().text());
        assertEquals(List.of(new Cue(0, SpeechEmotion.SAD)), reply.utterance().emotions());
    }

    @Test
    void unknownAlternateTagResetsAPreviousEmotionToTheSceneFallback() {
        var reply =
                ReplyProsody.parse("<emotion:sad> It fell. ［ Emotion = unknown ］ We're safe!", SpeechEmotion.RELIEVED);
        String text = "It fell. We're safe!";
        assertEquals(text, reply.utterance().text());
        assertEquals(
                List.of(new Cue(0, SpeechEmotion.SAD), new Cue(text.indexOf("We're"), SpeechEmotion.RELIEVED)),
                reply.utterance().emotions());
    }

    @ParameterizedTest
    @CsvSource({
        "'<emotion:cheerful Hi there!', 'Hi there!'",
        "'[emotion:cheerful! Hi there!', '! Hi there!'",
        "'<emotion: Hi there!', 'Hi there!'"
    })
    void unclosedTagsStopAtTheFirstWhitespaceOrSentenceBoundary(String raw, String text) {
        assertEquals(
                text,
                ReplyProsody.parse(raw, SpeechEmotion.FRIENDLY).utterance().text());
    }

    @Test
    void closingTagsEndTheirSpanAndNeverReachThePlayer() {
        // Seen in game on 12-03 from the events model: wrapped spans leaked "</emotion:concerned>" into chat.
        var reply = ReplyProsody.parse(
                "<emotion:concerned>Uh-oh, you are hungry! 饿了。</emotion:concerned> Let's find food. </emotion:friendly>",
                SpeechEmotion.FRIENDLY);
        String text = "Uh-oh, you are hungry! 饿了。 Let's find food.";
        assertEquals(text, reply.utterance().text().strip());
        assertEquals(
                List.of(new Cue(0, SpeechEmotion.CONCERNED), new Cue(text.indexOf("Let's"), SpeechEmotion.FRIENDLY)),
                reply.utterance().emotions());
    }

    @Test
    void finalScrubRemovesClosingTags() {
        var line = new dev.friendai.foundation.speech.SpeechUtterance(
                "Run! </emotion:urgent> Now [ / emotion = sad ]", List.of());
        assertEquals(
                "Run! Now", ReplyProsody.stripResidualTags(line).text().strip().replaceAll("\\s+", " "));
    }

    @Test
    void ordinaryBracketedHintsRemainPlainText() {
        String text = "Check the furnace [熔炉], crafting table ［工作台］ and cave 【矿洞】.";
        assertEquals(
                text,
                ReplyProsody.parse(text, SpeechEmotion.FRIENDLY).utterance().text());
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
