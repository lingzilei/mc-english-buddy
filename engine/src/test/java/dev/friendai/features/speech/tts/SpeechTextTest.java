package dev.friendai.features.speech.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.features.speech.tts.SpeechText.Segment;
import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.foundation.speech.SpeechUtterance;
import java.util.List;
import org.junit.jupiter.api.Test;

class SpeechTextTest {
    @Test
    void splitsAtTheExistingSentenceBoundariesAndPreservesInlineChangesAfterCleaning() {
        String reply = "[等等！] **Just dirt**, but [wait here](https://example.com) for me! Look again.";
        var tagged = new SpeechUtterance(
                reply, List.of(new Cue(0, SpeechEmotion.CALM), new Cue(reply.indexOf("wait"), SpeechEmotion.CURIOUS)));

        assertEquals(
                List.of(
                        new SpeechUtterance(
                                "Just dirt, but wait here for me!",
                                List.of(new Cue(0, SpeechEmotion.CALM), new Cue(15, SpeechEmotion.CURIOUS))),
                        new SpeechUtterance("Look again.", List.of(new Cue(0, SpeechEmotion.CURIOUS)))),
                SpeechText.cleanAndSplit(tagged, 150, true, true));
    }

    @Test
    void keepsTheOldGroupingAndNoDeliveryInstructionWhenEmotionsAreOff() {
        String reply = "Just dirt. [泥土] Look again.";
        var tagged = new SpeechUtterance(
                reply, List.of(new Cue(0, SpeechEmotion.CALM), new Cue(reply.indexOf("Look"), SpeechEmotion.EXCITED)));

        assertEquals(
                List.of(SpeechUtterance.plain("Just dirt. Look again.")),
                SpeechText.cleanAndSplit(tagged, 150, true, false));
        assertEquals(
                List.of(new SpeechUtterance("Just dirt. Look again.", List.of(new Cue(0, SpeechEmotion.CALM)))),
                SpeechText.cleanAndSplit(SpeechUtterance.plain(reply), 150, true, true));
    }

    @Test
    void recomputesRelativeOffsetsWhenTheLengthLimitSplitsAnAnnotatedSentence() {
        var tagged = new SpeechUtterance(
                "aaaa bbbb cccc dddd", List.of(new Cue(0, SpeechEmotion.CALM), new Cue(15, SpeechEmotion.EXCITED)));

        assertEquals(
                List.of(
                        new SpeechUtterance("aaaa bbbb", List.of(new Cue(0, SpeechEmotion.CALM))),
                        new SpeechUtterance(
                                "cccc dddd",
                                List.of(new Cue(0, SpeechEmotion.CALM), new Cue(5, SpeechEmotion.EXCITED)))),
                SpeechText.cleanAndSplit(tagged, 9, false, true));
    }

    @Test
    void splitsCleanedSentencesIntoClipsAtEmotionChanges() {
        String text = "[先看] **Just dirt**, but [wait here](https://example.com), look again.";
        var tagged = new SpeechUtterance(
                text, List.of(new Cue(0, SpeechEmotion.CALM), new Cue(text.indexOf("wait"), SpeechEmotion.CURIOUS)));
        assertEquals(
                List.of(
                        new Segment("Just dirt, but", SpeechEmotion.CALM),
                        new Segment("wait here, look again.", SpeechEmotion.CURIOUS)),
                segments(tagged));
    }

    @Test
    void mergesShortFragmentsForwardAndKeepsTwoWordsAsAClip() {
        String text = "Oh, wait, look there, gems, right behind you!";
        var tagged = new SpeechUtterance(
                text,
                List.of(
                        new Cue(0, SpeechEmotion.CALM),
                        new Cue(text.indexOf("wait"), SpeechEmotion.URGENT),
                        new Cue(text.indexOf("look"), SpeechEmotion.CURIOUS),
                        new Cue(text.indexOf("gems"), SpeechEmotion.PROUD),
                        new Cue(text.indexOf("right"), SpeechEmotion.EXCITED)));
        assertEquals(
                List.of(
                        new Segment("Oh, wait, look there,", SpeechEmotion.CURIOUS),
                        new Segment("gems, right behind you!", SpeechEmotion.EXCITED)),
                segments(tagged));
    }

    @Test
    void mergesAShortEndingIntoItsPredecessorWithTheLaterEmotion() {
        String text = "Just dirt, look here, diamonds!";
        var tagged = new SpeechUtterance(
                text,
                List.of(
                        new Cue(0, SpeechEmotion.CALM),
                        new Cue(text.indexOf("look"), SpeechEmotion.CURIOUS),
                        new Cue(text.indexOf("diamonds"), SpeechEmotion.EXCITED)));
        assertEquals(
                List.of(
                        new Segment("Just dirt,", SpeechEmotion.CALM),
                        new Segment("look here, diamonds!", SpeechEmotion.EXCITED)),
                segments(tagged));
        assertEquals(
                List.of(new Segment("Oh, diamonds!", SpeechEmotion.EXCITED)),
                segments(new SpeechUtterance(
                        "Oh, diamonds!", List.of(new Cue(0, SpeechEmotion.CALM), new Cue(4, SpeechEmotion.EXCITED)))));
        assertEquals(
                List.of(new Segment("Yes!", SpeechEmotion.FRIENDLY)),
                segments(new SpeechUtterance("Yes!", List.of(new Cue(0, SpeechEmotion.FRIENDLY)))));
    }

    @Test
    void keepsHanPhrasesWithNoSpacesAndJoinsAShortInterjection() {
        String text = "都是泥土，哇，发现钻石！";
        var tagged = new SpeechUtterance(
                text,
                List.of(
                        new Cue(0, SpeechEmotion.CALM),
                        new Cue(text.indexOf("哇"), SpeechEmotion.SURPRISED),
                        new Cue(text.indexOf("发现"), SpeechEmotion.EXCITED)));
        assertEquals(
                List.of(new Segment("都是泥土，", SpeechEmotion.CALM), new Segment("哇，发现钻石！", SpeechEmotion.EXCITED)),
                segments(tagged));
    }

    @Test
    void aShortEndingTakesTheNearestClipBeforeEqualStylesAreJoined() {
        String text = "Just dirt, huh, keep looking, diamonds!";
        var tagged = new SpeechUtterance(
                text,
                List.of(
                        new Cue(0, SpeechEmotion.CALM),
                        new Cue(text.indexOf("huh"), SpeechEmotion.CURIOUS),
                        new Cue(text.indexOf("keep"), SpeechEmotion.CALM),
                        new Cue(text.indexOf("diamonds"), SpeechEmotion.EXCITED)));
        assertEquals(
                List.of(
                        new Segment("Just dirt,", SpeechEmotion.CALM),
                        new Segment("huh, keep looking, diamonds!", SpeechEmotion.EXCITED)),
                segments(tagged));
    }

    private static List<Segment> segments(SpeechUtterance tagged) {
        return SpeechText.cleanAndSplit(tagged, 150, true, true).stream()
                .flatMap(sentence -> SpeechText.splitByEmotion(sentence).stream())
                .toList();
    }

    @Test
    void chineseHintsAreSilentEvenWhenTheyContainPunctuation() {
        assertEquals(
                List.of("Let's make a torch. Ready?"),
                SpeechText.cleanAndSplit("Let's make a torch. [做火把！] Ready?", 150, true));
        assertEquals(List.of(), SpeechText.cleanAndSplit("[往家走]", 150, true));
        assertEquals(List.of("Pick [torch]."), SpeechText.cleanAndSplit("Pick [torch].", 150, true));
    }

    @Test
    void dropsAnUnclosedFullWidthChineseHintAtTheEndOfSpeech() {
        assertEquals(List.of("Go home."), SpeechText.cleanAndSplit("Go home. （往家走！", 150, true));
        assertEquals(List.of("Go home."), SpeechText.cleanAndSplit("Go home. 【往家走！", 150, true));
        assertEquals(List.of("Go home. （往家走！"), SpeechText.cleanAndSplit("Go home. （往家走！", 150, false));
        assertEquals(List.of("Go home. （then rest"), SpeechText.cleanAndSplit("Go home. （then rest", 150, true));
    }

    @Test
    void stripsMarkdownEmphasisAndCode() {
        assertEquals(List.of("Hello world"), SpeechText.cleanAndSplit("**Hello** `world`", 100));
        assertEquals(List.of("Hello"), SpeechText.cleanAndSplit("```java\nint x = 1;\n```\nHello", 100));
    }

    @Test
    void keepsLinkLabelsAndDropsUrls() {
        assertEquals(List.of("Read this now."), SpeechText.cleanAndSplit("Read [this](https://example.com) now.", 100));
        assertEquals(List.of("Go to now."), SpeechText.cleanAndSplit("Go to https://example.com/x now.", 100));
    }

    @Test
    void splitsAtSentencesAndSpaces() {
        assertEquals(
                List.of("First sentence.", "Second sentence!"),
                SpeechText.cleanAndSplit("First sentence. Second sentence!", 20));
        assertEquals(List.of("aaaa bbbb", "cccc dddd"), SpeechText.cleanAndSplit("aaaa bbbb cccc dddd", 9));
    }

    @Test
    void blankInputProducesNothing() {
        assertEquals(List.of(), SpeechText.cleanAndSplit("   ", 100));
        assertEquals(List.of(), SpeechText.cleanAndSplit(null, 100));
    }

    @Test
    void ordinaryChineseInBracketsIsSpokenByDefault() {
        assertEquals(List.of("Say [你好]."), SpeechText.cleanAndSplit("Say [你好].", 100));
        assertEquals(List.of("Go now."), SpeechText.cleanAndSplit("Go （走）【快走】 now. [往家走", 100, true));
        assertEquals(List.of("Go （走）【快走】 now. [往家走"), SpeechText.cleanAndSplit("Go （走）【快走】 now. [往家走", 100));
    }
}
