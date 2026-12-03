package dev.friendai.task;

import java.util.Optional;

/** Narrow task-runner operations used by world-feature policies without exposing the server execution coordinator. */
public interface TaskExecutionPort {
    boolean paused();

    boolean suspended();

    String currentToolName();

    Optional<Task> current();

    /** Whether the autonomous reflex may take over the drops left by this death. */
    boolean mayRecoverDropsAutonomously(long deathTick);

    /** Start the accepted next action on this body, including after a portal replaces the previous body. */
    int start(Task task, String toolName);

    void interrupt(Task task, String toolName);

    void notice(String text);

    /** A progress observation which does not warrant a separate conversation turn. */
    default void routineNotice(String text) {
        notice(text);
    }

    Hold acquireCombatHold();

    /** A hold for drinking or eating: the runner is frozen for the few ticks the item needs. */
    Hold acquireSelfCareHold();

    interface Hold extends AutoCloseable {
        @Override
        void close();
    }
}
