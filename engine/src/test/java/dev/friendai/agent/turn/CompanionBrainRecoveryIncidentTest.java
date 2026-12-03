package dev.friendai.agent.turn;

import static dev.friendai.testutil.FakeGateway.call;
import static dev.friendai.testutil.FakeGateway.calls;
import static dev.friendai.testutil.FakeGateway.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.route.PlannerMode;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * One blocked job cannot spawn a chain of unrelated work: after the shared budget is spent the turn that carries
 * the next failure asks the event profile for a notice. A changed world fact or an explicit
 * owner line makes another attempt eligible, and unrelated news keeps its tools.
 */
class CompanionBrainRecoveryIncidentTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private FakeGateway gateway;
    private FakeGateway events;
    private FakeToolExecutor tools;
    private RecordingSpeaker speaker;
    private ManualScheduler scheduler;
    private CompanionBrain brain;

    @BeforeEach
    void setUp() {
        gateway = new FakeGateway();
        events = new FakeGateway();
        tools = new FakeToolExecutor();
        speaker = new RecordingSpeaker();
        scheduler = new ManualScheduler();
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                tools,
                () -> "state",
                speaker,
                scheduler,
                AccessResolver.of(OWNER, new HashSet<UUID>()::contains));
    }

    /** A plan stops at job #12 for a target it cannot reach. */
    private void postBlockedPlan() {
        brain.post(new BrainEvent.PlanBlocked(7, "mine stone", 12, "go_to", "couldn't reach the target", 5));
    }

    /** One stand-alone job fails while the blocked plan is still open: a remedy of it, not a new incident. */
    private void postFailedRemedy(int taskId, String extra) {
        brain.post(new BrainEvent.TaskFinished(taskId, 1, 0, "excavate", false, "can't reach the ore", extra));
    }

    private void armPauseNarration() {
        brain.setEventsGateway(() -> events);
        events.enqueue(text("I tried a couple of ways. Could you help me pick another spot?"));
    }

    /** Drives the incident to its budget: the block plus two failed remedies. */
    private void spendTheIncident() {
        armPauseNarration();
        gateway.enqueue(text("I will reach it another way."));
        gateway.enqueue(text("That did not work either."));
        postBlockedPlan();
        postFailedRemedy(1, "facts: +1 cobblestone");
        postFailedRemedy(2, "facts: +1 cobblestone");
        brain.setEventsGateway(() -> null);
    }

    @Test
    void exhaustedRecoveryNarratesOnceWithoutAnotherRepairRequest() {
        spendTheIncident();
        postFailedRemedy(3, "facts: +1 cobblestone");
        postFailedRemedy(4, "facts: +1 cobblestone");

        assertEquals(2, gateway.requests.size());
        assertEquals(1, events.requests.size());
        assertTrue(events.requests.getFirst().tools().isEmpty());
        assertTrue(lastUserText(events.requests.getFirst()).contains("target not reachable"));
        assertEquals("I tried a couple of ways. Could you help me pick another spot?", speaker.said.getLast());
        assertTrue(speaker.messages.isEmpty());
    }

    @Test
    void theConfiguredLimitMakesOneSpeakingOnlyRequest() {
        brain.setAgentSettings(() ->
                new AgentSettings(true, AgentSettings.Autonomy.ASSISTIVE, 3, 30, 24_000, 20, PlannerMode.OFF, 2, 0));
        armPauseNarration();
        gateway.enqueue(text("I will reach it another way."));
        postBlockedPlan();
        postFailedRemedy(1, "facts: +1 cobblestone");

        assertEquals(1, gateway.requests.size());
        assertFalse(gateway.requests.getFirst().tools().isEmpty());
        assertEquals(1, events.requests.size());
        assertTrue(events.requests.getFirst().tools().isEmpty());
        assertEquals(2, speaker.said.size());
        assertTrue(speaker.messages.isEmpty());
        assertFalse(brain.isThinking());
    }

    @Test
    void aWaitUsesTheEventsProfileAndRespectsTheConfiguredCooldown() {
        brain.setAgentSettings(() ->
                new AgentSettings(true, AgentSettings.Autonomy.ASSISTIVE, 3, 30, 24_000, 20, PlannerMode.AUTO, 2, 2));
        var events = new FakeGateway();
        events.enqueue(text("We need a pickaxe first. Can you bring one?"));
        events.enqueue(text("Could you grab a pickaxe for us?"));
        brain.setEventsGateway(() -> events);

        brain.post(waitingForPickaxe());
        scheduler.advance(1_999);
        brain.post(waitingForPickaxe());
        assertEquals(1, events.requests.size());
        assertEquals(List.of("We need a pickaxe first. Can you bring one?"), speaker.said);
        assertTrue(events.requests.getFirst().tools().isEmpty());
        assertTrue(lastUserText(events.requests.getFirst()).contains("waiting for a pickaxe"));
        assertTrue(lastUserText(events.requests.getFirst()).contains("plan #7"));
        assertTrue(gateway.requests.isEmpty());
        assertTrue(speaker.messages.isEmpty());

        scheduler.advance(1);
        brain.post(waitingForPickaxe());
        assertEquals(2, events.requests.size());

        gateway.enqueue(text("I will look for a route."));
        postBlockedPlan();
        assertEquals(1, gateway.requests.size(), "waiting notices do not spend the repair budget");
    }

    @Test
    void aModelEchoCannotSpeakPlanOrJobNumbersOrTheVerbatimDiagnostic() {
        var events = new FakeGateway();
        events.enqueue(text("Plan #7 is waiting at job #12."));
        events.enqueue(text("I'm still waiting for a pickaxe."));
        brain.setEventsGateway(() -> events);
        brain.post(waitingForPickaxe());
        scheduler.advance(300_000);
        brain.post(waitingForPickaxe());

        assertEquals(2, events.requests.size());
        assertTrue(speaker.said.isEmpty());
        assertTrue(speaker.messages.isEmpty());
    }

    private static BrainEvent.PlanBlocked waitingForPickaxe() {
        return new BrainEvent.PlanBlocked(
                7, "mine stone", 12, "mine_blocks", "waiting for a pickaxe", 5, true, "", Optional.empty(), true);
    }

    @Test
    void aTerminalBlockerDiscardsTheInFlightOrderAndAsksTheEventsProfileToExplain() {
        events.enqueue(text("I couldn't find anything safe to eat here. Can we look somewhere else?"));
        brain.setEventsGateway(() -> events);
        var pending = gateway.enqueuePending();
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "find some food", BrainEvent.Source.CHAT));
        var facts =
                new TaskWorkResult(List.of(), TaskWorkResult.NO_LOCAL_REMEDY, "no local food", "wait for a new source");
        brain.post(new BrainEvent.TaskFinished(3, 0, 0, "get_food", false, "no local food", "", Optional.of(facts)));
        pending.complete(calls("I'll fetch more food.", call("try-again", "get_food")));

        assertEquals(1, gateway.requests.size());
        assertEquals(1, events.requests.size());
        assertTrue(events.requests.getFirst().tools().isEmpty());
        assertTrue(lastUserText(events.requests.getFirst()).contains("no local food"));
        assertTrue(speaker.messages.isEmpty());
        assertEquals(List.of("I couldn't find anything safe to eat here. Can we look somewhere else?"), speaker.said);
        assertTrue(tools.executed.isEmpty());
        assertFalse(brain.isThinking());
    }

    @Test
    void aSpentIncidentDoesNotRequestOrExecuteAnotherRemedy() {
        armPauseNarration();
        gateway.enqueue(text("I will reach it another way."));
        gateway.enqueue(text("That did not work either."));
        gateway.enqueue(calls("[silent]", call("c1", "queue_add")));
        postBlockedPlan();
        postFailedRemedy(1, "facts: +1 cobblestone");
        postFailedRemedy(2, "facts: +1 cobblestone");

        assertEquals(2, gateway.requests.size(), "the provider never receives the spent turn");
        assertTrue(tools.executed.isEmpty(), "the paused turn starts no work");
        assertEquals(1, events.requests.size(), "the owner still hears what blocks it");
        assertTrue(events.requests.getFirst().tools().isEmpty());
    }

    @Test
    void aChangedFactMakesAnotherAttemptEligible() {
        spendTheIncident();
        gateway.enqueue(text("Now I can reach it."));

        postFailedRemedy(3, "facts: +1 cobblestone, +4 oak_log");

        assertEquals(3, gateway.requests.size());
        assertFalse(gateway.requests.get(2).tools().isEmpty(), "a new fact is a changed world, not the same blocker");
        assertFalse(lastUserText(gateway.requests.get(2)).contains("[recovery] paused"));
    }

    @Test
    void theOwnersOwnLineMakesAnotherAttemptEligible() {
        spendTheIncident();
        gateway.enqueue(text("Then I will ask you for a different spot."));

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "try from the other side", BrainEvent.Source.CHAT));

        assertEquals(3, gateway.requests.size());
        assertFalse(gateway.requests.get(2).tools().isEmpty());
    }

    @Test
    void unrelatedNewsKeepsItsToolsAfterThePause() {
        spendTheIncident();
        gateway.enqueue(text("Noted."));

        brain.post(new BrainEvent.WorldNotice("the furnace finished"));

        assertEquals(3, gateway.requests.size());
        assertFalse(gateway.requests.get(2).tools().isEmpty(), "another job is not part of this incident");
    }

    @Test
    void aSettledPlanClosesItsIncident() {
        spendTheIncident();
        gateway.enqueue(text("The plan is done."));
        gateway.enqueue(text("A new attempt."));

        brain.post(new BrainEvent.PlanFinished(7, "mine stone", true, "done"));
        postFailedRemedy(3, "facts: +1 cobblestone");

        assertEquals(4, gateway.requests.size());
        assertFalse(gateway.requests.get(3).tools().isEmpty(), "a fresh incident starts with its own budget");
        assertFalse(lastUserText(gateway.requests.get(3)).contains("[recovery] paused"));
    }

    @Test
    void aManualRepairRequestMakesAnotherAttemptEligible() {
        spendTheIncident();
        gateway.enqueue(text("Repairing the plan."));
        gateway.enqueue(text("The repair did not hold."));

        brain.post(new BrainEvent.Replan(7, "manual repair"));
        postFailedRemedy(3, "facts: +1 cobblestone");

        assertEquals(4, gateway.requests.size());
        assertFalse(gateway.requests.get(2).tools().isEmpty(), "an explicit repair request reopens the work");
        assertFalse(
                lastUserText(gateway.requests.get(3)).contains("[recovery] paused"),
                "the repair started the budget again, so one more failure is inside it");
        assertFalse(gateway.requests.get(3).tools().isEmpty());
    }

    @Test
    void aStopEndsTheEpisodeAndAFreshOneGetsItsOwnBudget() {
        spendTheIncident();

        brain.cancel();
        gateway.enqueue(text("Trying again after the stop."));
        postFailedRemedy(3, "facts: +1 cobblestone");

        assertEquals(3, gateway.requests.size(), "a late event after a stop still starts one fresh turn");
        assertFalse(gateway.requests.get(2).tools().isEmpty(), "the stopped episode cannot gate the new one");
    }

    @Test
    void aDecisionThatChangesWhileTheReminderIsInFlightSuppressesItsReply() {
        var pending = events.enqueuePending();
        brain.setEventsGateway(() -> events);
        var stillWaiting = new java.util.concurrent.atomic.AtomicBoolean(true);
        brain.post(new BrainEvent.BlockerNotice(
                "[event] plan #7 still needs a decision at job #12: waiting for a pickaxe",
                "waiting for a pickaxe",
                stillWaiting::get));
        assertEquals(1, events.requests.size());

        stillWaiting.set(false);
        pending.complete(text("Could you bring me a pickaxe when you have a moment?"));

        assertTrue(speaker.said.isEmpty());
        assertTrue(speaker.messages.isEmpty());
        assertFalse(brain.isThinking());
    }

    private static String lastUserText(FakeGateway.Request request) {
        List<Message> messages = request.messages();
        for (int index = messages.size() - 1; index >= 0; index--) {
            if (messages.get(index).role() == Role.USER) {
                return messages.get(index).text();
            }
        }
        return "";
    }
}
