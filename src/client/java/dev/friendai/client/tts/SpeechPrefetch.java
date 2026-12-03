package dev.friendai.client.tts;

import dev.friendai.features.speech.tts.SpeechQueue;
import dev.friendai.features.speech.tts.TtsClip;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Owns the single synthesis slot, which moves from the current utterance to the next when playback begins. */
final class SpeechPrefetch<T> {
    record Work<T>(T item, CompletableFuture<TtsClip> clip) {}

    private final SpeechQueue<T> queue = new SpeechQueue<>();
    private final Function<T, CompletableFuture<TtsClip>> synthesize;
    private Work<T> pending;
    private boolean playing;

    SpeechPrefetch(Function<T, CompletableFuture<TtsClip>> synthesize) {
        this.synthesize = synthesize;
    }

    void addAll(List<T> items) {
        items.forEach(queue::add);
        if (playing && queue.peek() != null) begin(queue.peek());
    }

    Work<T> poll() {
        T item = queue.poll();
        return item == null ? null : begin(item);
    }

    Work<T> begin(T item) {
        if (pending != null && pending.item().equals(item)) return pending;
        cancelSynthesis();
        pending = new Work<>(item, synthesize.apply(item));
        return pending;
    }

    void playing(Work<T> work, boolean prefetch) {
        if (pending != work) return;
        pending = null;
        playing = prefetch;
        if (prefetch && queue.peek() != null) begin(queue.peek());
    }

    void finished() {
        playing = false;
    }

    boolean isSynthesizing() {
        return pending != null;
    }

    int size() {
        return queue.size();
    }

    void clear() {
        queue.clear();
        playing = false;
        cancelSynthesis();
    }

    private void cancelSynthesis() {
        if (pending != null) pending.clip().cancel(true);
        pending = null;
    }
}
