package dev.friendai.server.execution;

import java.util.ArrayDeque;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Serializes task events for one companion: an event raised inside a transition is queued and flushed once the
 * transition settles, so a listener can never reenter a half-finished queue update. A notice raised before a
 * sink is attached is kept (bounded) and replayed when it arrives.
 */
final class TaskEventDispatcher {
    private TaskEventSink sink;
    private final ArrayDeque<Consumer<TaskEventSink>> pending = new ArrayDeque<>();
    private final ArrayDeque<Consumer<TaskEventSink>> pendingNotices = new ArrayDeque<>();
    private int transitionDepth;
    private boolean flushing;

    /** Attaches the sink, replaying every notice that was raised before it existed. */
    void sink(TaskEventSink eventSink) {
        this.sink = eventSink;
        if (eventSink != null) {
            for (Consumer<TaskEventSink> notice : pendingNotices) emit(notice);
            pendingNotices.clear();
        }
    }

    /** Delivers now, or queues until the current transition settles when one is open. */
    void emit(Consumer<TaskEventSink> event) {
        if (sink == null) return;
        if (transitionDepth > 0 || flushing) {
            pending.addLast(event);
            return;
        }
        event.accept(sink);
    }

    void notice(String text) {
        publishNotice(text, target -> target.onNotice(text));
    }

    void recoveryNotice(String text) {
        publishNotice(text, target -> target.onRecoveryNotice(text));
    }

    void routineNotice(String text) {
        publishNotice(text, target -> target.onRoutineNotice(text));
    }

    /** Keep the original callback for replay once a sink attaches. */
    private void publishNotice(String text, Consumer<TaskEventSink> callback) {
        if (sink != null) {
            emit(callback);
        } else if (text != null) {
            if (pendingNotices.size() == 16) pendingNotices.removeFirst();
            pendingNotices.addLast(callback);
        }
    }

    <T> T inTransition(Supplier<T> action) {
        transitionDepth++;
        try {
            return action.get();
        } finally {
            transitionDepth--;
            if (transitionDepth == 0) flush();
        }
    }

    void inTransition(Runnable action) {
        inTransition(() -> {
            action.run();
            return null;
        });
    }

    /** True once a sink is attached; an event raised before it is not delivered anywhere. */
    boolean hasSink() {
        return sink != null;
    }

    /** Flushes anything queued by a transition that was opened outside {@link #inTransition}. */
    void flush() {
        if (flushing || sink == null) return;
        flushing = true;
        try {
            while (!pending.isEmpty()) pending.removeFirst().accept(sink);
        } finally {
            flushing = false;
        }
    }
}
