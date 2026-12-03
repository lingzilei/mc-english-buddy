package dev.friendai.client.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.speech.tts.TtsClip;
import dev.friendai.foundation.speech.SpeechEmotion;
import dev.friendai.foundation.speech.SpeechEmotion.Cue;
import dev.friendai.foundation.speech.SpeechUtterance;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class SpeechPrefetchTest {
    private final List<String> requests = new ArrayList<>();
    private final LinkedHashMap<String, CompletableFuture<TtsClip>> replies = new LinkedHashMap<>();
    private final SpeechPrefetch<String> speech = new SpeechPrefetch<>(text -> {
        requests.add(text);
        var reply = new CompletableFuture<TtsClip>();
        replies.put(text, reply);
        return reply;
    });

    @Test
    void identicalWordsInDifferentTonesHaveSeparatePrefetchedClips() {
        var requests = new ArrayList<SpeechEmotion>();
        var queue = new SpeechPrefetch<SpeechRuntime.Chunk>(item -> {
            requests.add(item.utterance().lastEmotion());
            return new CompletableFuture<>();
        });
        var calm = chunk("Run!", new Cue(0, SpeechEmotion.CALM));
        var urgent = chunk("Run!", new Cue(0, SpeechEmotion.URGENT));
        var first = queue.begin(calm);
        var second = queue.begin(urgent);
        assertNotSame(first.clip(), second.clip());
        assertSame(
                second.clip(),
                queue.begin(chunk("Run!", new Cue(0, SpeechEmotion.URGENT))).clip());
        assertEquals(List.of(SpeechEmotion.CALM, SpeechEmotion.URGENT), requests);
    }

    @Test
    void thePrefetchKeyIncludesThePositionAndToneOfEveryChange() {
        String text = "Dirt, wait here, diamonds!";
        var queue = new SpeechPrefetch<SpeechRuntime.Chunk>(item -> new CompletableFuture<>());
        var first = queue.begin(chunk(
                text,
                new Cue(0, SpeechEmotion.CALM),
                new Cue(6, SpeechEmotion.CURIOUS),
                new Cue(17, SpeechEmotion.EXCITED)));
        var differentPosition = queue.begin(chunk(
                text,
                new Cue(0, SpeechEmotion.CALM),
                new Cue(11, SpeechEmotion.CURIOUS),
                new Cue(17, SpeechEmotion.EXCITED)));
        var differentTone = queue.begin(chunk(
                text,
                new Cue(0, SpeechEmotion.CALM),
                new Cue(11, SpeechEmotion.SURPRISED),
                new Cue(17, SpeechEmotion.EXCITED)));

        assertNotSame(first.clip(), differentPosition.clip());
        assertNotSame(differentPosition.clip(), differentTone.clip());
        assertSame(
                differentTone.clip(),
                queue.begin(chunk(
                                text,
                                new Cue(0, SpeechEmotion.CALM),
                                new Cue(11, SpeechEmotion.SURPRISED),
                                new Cue(17, SpeechEmotion.EXCITED)))
                        .clip());
    }

    private static SpeechRuntime.Chunk chunk(String text, Cue... cues) {
        return new SpeechRuntime.Chunk(new SpeechUtterance(text, List.of(cues)), null, null);
    }

    @Test
    void startsOnlyTheNextSynthesisDuringPlaybackAndReusesItsClip() {
        speech.addAll(List.of("one"));
        var current = speech.poll();
        speech.addAll(List.of("two"));
        assertEquals(List.of("one"), requests);
        current.clip().complete(new TtsClip(new byte[] {1, 2}, 24_000));

        speech.playing(current, true);
        speech.addAll(List.of("three"));
        assertEquals(List.of("one", "two"), requests);
        speech.finished();
        assertSame(replies.get("two"), speech.poll().clip());
        assertEquals(List.of("one", "two"), requests);
    }

    @Test
    void stopCancelsThePrefetchAndALateResultCannotEnterAFreshQueue() {
        speech.addAll(List.of("one"));
        var current = speech.poll();
        current.clip().complete(new TtsClip(new byte[] {1, 2}, 24_000));
        speech.playing(current, true);
        speech.addAll(List.of("two")); // The next streamed sentence arrived during playback.
        var late = replies.get("two");

        speech.clear();
        assertTrue(late.isCancelled());
        assertFalse(late.complete(new TtsClip(new byte[] {3, 4}, 24_000)));
        assertNull(speech.poll());

        speech.addAll(List.of("fresh"));
        assertEquals("fresh", speech.poll().item());
        assertEquals(List.of("one", "two", "fresh"), requests);
    }

    @Test
    void aFullQueueBurstSynthesizesOnlyTheSurvivingHead() {
        speech.addAll(List.of("playing"));
        var current = speech.poll();
        int capacity = dev.friendai.features.speech.tts.SpeechQueue.CAPACITY;
        speech.addAll(java.util.stream.IntStream.range(0, capacity)
                .mapToObj(i -> "old" + i)
                .toList());
        speech.playing(current, true);

        speech.addAll(List.of("new0", "new1", "new2"));

        assertEquals(List.of("playing", "old0", "old3"), requests);
        assertTrue(replies.get("old0").isCancelled());
        speech.finished();
        assertSame(replies.get("old3"), speech.poll().clip());
    }
}
