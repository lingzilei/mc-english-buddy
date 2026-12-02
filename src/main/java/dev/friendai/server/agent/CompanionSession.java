package dev.friendai.server.agent;

import dev.friendai.agent.plan.Planner;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.CompanionBrain;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.agent.turn.SkillTurnSession;
import dev.friendai.agent.turn.Speaker;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.foundation.teaching.TeachingContext;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

/** Mutable agent state bound to one owner; entity changes invalidate the brain before rebinding. */
public final class CompanionSession {
    private final UUID owner;
    private final TradingTurnAuthority tradingAuthority;
    private final OwnerProfileObserver profileObserver;
    private final Set<Long> replacedPlans = new HashSet<>();
    /** Runtime-only replan budget for plans that have no goal to carry one. */
    private final dev.friendai.agent.plan.ReplanBudget planReplans = new dev.friendai.agent.plan.ReplanBudget();

    private final ArrayDeque<String> verifiedFacts = new ArrayDeque<>();
    private CompanionEntity companion;
    private CompanionBrain brain;
    private LlmGateway gatewayOverride;
    private UnaryOperator<Speaker> speakerWrapper = UnaryOperator.identity();
    private Planner plannerOverride;
    private long lastGoalTick;
    private int nudgeStreak;
    private String logSession = "";
    private long createdGoalTurn;
    private long createdGoalId;
    private final Map<Integer, LocalTask> localTasks = new HashMap<>();

    record LocalTask(UUID requester, AccessLevel access, BrainEvent.Source source) {}

    public CompanionSession(UUID owner, MemoryBook memory) {
        this.owner = Objects.requireNonNull(owner);
        this.tradingAuthority = new TradingTurnAuthority(owner);
        this.profileObserver = new OwnerProfileObserver(owner, Objects.requireNonNull(memory));
    }

    public UUID owner() {
        return owner;
    }

    void noteCreatedGoal(long turn, long goalId) {
        createdGoalTurn = turn;
        createdGoalId = goalId;
    }

    long goalCreatedInTurn(long turn) {
        return turn > 0 && createdGoalTurn == turn ? createdGoalId : 0L;
    }

    void trackLocalTask(int id, Caller requester, BrainEvent.Source source) {
        localTasks.put(id, new LocalTask(requester.uuid(), requester.access(), source));
    }

    LocalTask settleLocalTask(int id) {
        return localTasks.remove(id);
    }

    /** The id this session's durable records carry; empty until the brain attaches. */
    public String logSession() {
        return logSession;
    }

    void logSession(String id) {
        this.logSession = id == null ? "" : id;
    }

    public boolean isThinking() {
        return brain != null && brain.isThinking();
    }

    public boolean hasPendingWork() {
        return brain != null && brain.hasPendingWork();
    }

    public SkillTurnSession skillSession() {
        return brain == null ? SkillTurnSession.NONE : brain.skillSession();
    }

    public TeachingContext teachingContext() {
        return brain == null ? null : brain.teachingContext();
    }

    public TradingTurnAuthority tradingAuthority() {
        return tradingAuthority;
    }

    CompanionEntity companion() {
        return companion;
    }

    CompanionBrain brain() {
        return brain;
    }

    LlmGateway gatewayOverride() {
        return gatewayOverride;
    }

    UnaryOperator<Speaker> speakerWrapper() {
        return speakerWrapper;
    }

    Planner plannerOverride() {
        return plannerOverride;
    }

    OwnerProfileObserver profileObserver() {
        return profileObserver;
    }

    Set<Long> replacedPlans() {
        return replacedPlans;
    }

    dev.friendai.agent.plan.ReplanBudget planReplans() {
        return planReplans;
    }

    /** The last verified outcome facts, newest first: the planner must not re-prove them. */
    List<String> verifiedFacts() {
        return List.copyOf(verifiedFacts);
    }

    void noteVerified(java.util.Collection<String> facts) {
        for (String fact : facts) {
            verifiedFacts.addFirst(fact);
        }
        while (verifiedFacts.size() > 8) {
            verifiedFacts.removeLast();
        }
    }

    long lastGoalTick() {
        return lastGoalTick;
    }

    void lastGoalTick(long tick) {
        lastGoalTick = tick;
    }

    int nudgeStreak() {
        return nudgeStreak;
    }

    void incrementNudgeStreak() {
        nudgeStreak++;
    }

    void resetNudgeStreak() {
        nudgeStreak = 0;
    }

    void gatewayOverride(LlmGateway gateway) {
        gatewayOverride = gateway;
    }

    void speakerWrapper(UnaryOperator<Speaker> wrapper) {
        speakerWrapper = Objects.requireNonNull(wrapper);
    }

    void plannerOverride(Planner planner) {
        plannerOverride = planner;
    }

    void attach(CompanionEntity companion, CompanionBrain brain) {
        this.companion = Objects.requireNonNull(companion);
        this.brain = Objects.requireNonNull(brain);
        createdGoalTurn = 0;
        createdGoalId = 0;
        localTasks.clear();
    }

    void invalidateBrain() {
        CompanionBrain detached = brain;
        brain = null;
        companion = null;
        createdGoalTurn = 0;
        createdGoalId = 0;
        localTasks.clear();
        if (detached != null) detached.cancel();
    }
}
