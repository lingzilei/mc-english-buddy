package dev.friendai.client.tts;

import dev.friendai.features.speech.tts.SpeechQueue;
import dev.friendai.features.speech.tts.TtsClip;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Owns the single synthesis slot, which moves from the current utterance to the next when playback begins. */
final class SpeechPrefetch<T> {
    record Work<T>(T item, CompletableFuture<TtsClip> clip) {}

    private final SpeechQueue<Deque<T>> queue = new SpeechQueue<>();
    private final Function<T, CompletableFuture<TtsClip>> synthesize;
    private Deque<T> active;
    private Work<T> pending;
    private boolean playing;

    SpeechPrefetch(Function<T, CompletableFuture<TtsClip>> synthesize) {
        this.synthesize = synthesize;
    }

    /** Count each original utterance once, so its emotion changes cannot evict its own opening clips. */
    void addAll(List<List<T>> batches) {
        for (List<T> batch : batches) {
            queue.add(new ArrayDeque<>(batch));
        }
        if (playing) prefetchNext();
    }

    Work<T> poll() {
        if (active == null || active.isEmpty()) active = queue.poll();
        return active == null ? null : begin(active.removeFirst());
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
        if (prefetch) prefetchNext();
    }

    void finished() {
        playing = false;
    }

    boolean isSynthesizing() {
        return pending != null;
    }

    boolean hasQueued() {
        return nextBatch() != null;
    }

    void clear() {
        queue.clear();
        active = null;
        playing = false;
        cancelSynthesis();
    }

    private void prefetchNext() {
        Deque<T> next = nextBatch();
        if (next != null) begin(next.getFirst());
    }

    private Deque<T> nextBatch() {
        return active != null && !active.isEmpty() ? active : queue.peek();
    }

    private void cancelSynthesis() {
        if (pending != null) pending.clip().cancel(true);
        pending = null;
    }
}
