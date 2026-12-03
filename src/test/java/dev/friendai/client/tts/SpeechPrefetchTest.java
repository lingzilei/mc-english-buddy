package dev.friendai.client.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.stream.SpeechStreamBuffer;
import dev.friendai.features.speech.tts.SpeechQueue;
import dev.friendai.features.speech.tts.SpeechText.Segment;
import dev.friendai.features.speech.tts.TtsClip;
import dev.friendai.foundation.speech.SpeechEmotion;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
    void thePrefetchKeyUsesTheSegmentsWordsAndEmotion() {
        var requests = new ArrayList<Segment>();
        var queue = new SpeechPrefetch<SpeechRuntime.Chunk>(item -> {
            requests.add(item.segment());
            return new CompletableFuture<>();
        });
        var calm = chunk("Run inside!", SpeechEmotion.CALM);
        var urgent = chunk("Run inside!", SpeechEmotion.URGENT);
        var differentWords = chunk("Run outside!", SpeechEmotion.URGENT);
        var first = queue.begin(calm);
        var second = queue.begin(urgent);
        var third = queue.begin(differentWords);
        assertNotSame(first.clip(), second.clip());
        assertNotSame(second.clip(), third.clip());
        assertSame(
                third.clip(),
                queue.begin(chunk("Run outside!", SpeechEmotion.URGENT)).clip());
        assertEquals(List.of(calm.segment(), urgent.segment(), differentWords.segment()), requests);
    }

    @Test
    void prefetchesEverySegmentOfASentenceInOrderEvenWhenItExceedsQueueCapacity() {
        var sentence = IntStream.rangeClosed(0, SpeechQueue.CAPACITY)
                .mapToObj(i -> "part " + i)
                .toList();
        speech.addAll(List.of(sentence, List.of("next sentence")));

        var current = speech.poll();
        for (int i = 0; i < sentence.size(); i++) {
            assertEquals(sentence.get(i), current.item());
            assertEquals(i + 1, requests.size());
            current.clip().complete(new TtsClip(new byte[] {1, 2}, 24_000));
            speech.playing(current, true);

            String next = i + 1 < sentence.size() ? sentence.get(i + 1) : "next sentence";
            assertEquals(next, requests.getLast());
            var prefetched = replies.get(next);
            speech.finished();
            current = speech.poll();
            assertSame(prefetched, current.clip());
        }
        assertEquals("next sentence", current.item());
    }

    private static SpeechRuntime.Chunk chunk(String text, SpeechEmotion emotion) {
        return new SpeechRuntime.Chunk(new Segment(text, emotion), null, null);
    }

    @Test
    void startsOnlyTheNextSynthesisDuringPlaybackAndReusesItsClip() {
        speech.addAll(List.of(List.of("one")));
        var current = speech.poll();
        speech.addAll(List.of(List.of("two")));
        assertEquals(List.of("one"), requests);
        current.clip().complete(new TtsClip(new byte[] {1, 2}, 24_000));

        speech.playing(current, true);
        speech.addAll(List.of(List.of("three")));
        assertEquals(List.of("one", "two"), requests);
        speech.finished();
        assertSame(replies.get("two"), speech.poll().clip());
        assertEquals(List.of("one", "two"), requests);
    }

    @Test
    void stopCancelsThePrefetchAndALateResultCannotEnterAFreshQueue() {
        speech.addAll(List.of(List.of("one")));
        var current = speech.poll();
        current.clip().complete(new TtsClip(new byte[] {1, 2}, 24_000));
        speech.playing(current, true);
        speech.addAll(List.of(List.of("two"))); // The next streamed sentence arrived during playback.
        var late = replies.get("two");

        speech.clear();
        assertTrue(late.isCancelled());
        assertFalse(late.complete(new TtsClip(new byte[] {3, 4}, 24_000)));
        assertNull(speech.poll());

        speech.addAll(List.of(List.of("fresh")));
        assertEquals("fresh", speech.poll().item());
        assertEquals(List.of("one", "two", "fresh"), requests);
    }

    @Test
    void aFullQueueBurstSynthesizesOnlyTheSurvivingHead() {
        speech.addAll(List.of(List.of("playing")));
        var current = speech.poll();
        speech.addAll(IntStream.range(0, SpeechQueue.CAPACITY)
                .mapToObj(i -> List.of("old" + i))
                .toList());
        speech.playing(current, true);

        speech.addAll(List.of(List.of("new0"), List.of("new1"), List.of("new2")));

        assertEquals(List.of("playing", "old0", "old3"), requests);
        assertTrue(replies.get("old0").isCancelled());
        speech.finished();
        assertSame(replies.get("old3"), speech.poll().clip());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void oneStreamDeliveryNeverSynthesizesASentenceEvictedByThatDelivery(boolean streaming) {
        speech.addAll(List.of(List.of("playing")));
        var current = speech.poll();
        current.clip().complete(new TtsClip(new byte[] {1, 2}, 24_000));
        speech.playing(current, true);

        var buffer = new SpeechStreamBuffer();
        buffer.beginSession(1);
        int last = SpeechQueue.CAPACITY + 2;
        for (int sequence = 1; sequence <= last; sequence++) {
            buffer.offer(new SpeechStreamBuffer.Sentence(1, 1, sequence, "sentence " + sequence, sequence == last));
        }
        var arrival = buffer.offer(new SpeechStreamBuffer.Sentence(1, 1, 0, "sentence 0", false));
        SpeechRuntime.deliverStreamSpeech(
                arrival.ready(),
                streaming,
                new ArrayList<>(),
                sentences -> speech.addAll(sentences.stream()
                        .map(sentence -> List.of(sentence.text()))
                        .toList()));

        assertEquals(List.of("playing", "sentence 3"), requests);
        speech.finished();
        assertSame(replies.get("sentence 3"), speech.poll().clip());
    }
}
