package dev.friendai.client.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.speech.tts.TtsClip;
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
    void startsOnlyTheNextSynthesisDuringPlaybackAndReusesItsClip() {
        speech.add("one");
        var current = speech.poll();
        speech.add("two");
        assertEquals(List.of("one"), requests);
        current.clip().complete(new TtsClip(new byte[] {1, 2}, 24_000));

        speech.playing(current, true);
        speech.add("three");
        assertEquals(List.of("one", "two"), requests);
        speech.finished();
        assertSame(replies.get("two"), speech.poll().clip());
        assertEquals(List.of("one", "two"), requests);
    }

    @Test
    void stopCancelsThePrefetchAndALateResultCannotEnterAFreshQueue() {
        speech.add("one");
        var current = speech.poll();
        current.clip().complete(new TtsClip(new byte[] {1, 2}, 24_000));
        speech.playing(current, true);
        speech.add("two"); // The next streamed sentence arrived during playback.
        var late = replies.get("two");

        speech.clear();
        assertTrue(late.isCancelled());
        assertFalse(late.complete(new TtsClip(new byte[] {3, 4}, 24_000)));
        assertNull(speech.poll());

        speech.add("fresh");
        assertEquals("fresh", speech.poll().item());
        assertEquals(List.of("one", "two", "fresh"), requests);
    }
}
