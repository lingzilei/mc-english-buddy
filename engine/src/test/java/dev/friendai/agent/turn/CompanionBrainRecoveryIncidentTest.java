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
 * the next failure reports the blocker locally. A changed world fact or an explicit
 * owner line makes another attempt eligible, and unrelated news keeps its tools.
 */
class CompanionBrainRecoveryIncidentTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private FakeGateway gateway;
    private FakeToolExecutor tools;
    private RecordingSpeaker speaker;
    private ManualScheduler scheduler;
    private CompanionBrain brain;

    @BeforeEach
    void setUp() {
        gateway = new FakeGateway();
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

    /** Drives the incident to its budget: the block plus two failed remedies. */
    private void spendTheIncident() {
        gateway.enqueue(text("I will reach it another way."));
        gateway.enqueue(text("That did not work either."));
        postBlockedPlan();
        postFailedRemedy(1, "facts: +1 cobblestone");
        postFailedRemedy(2, "facts: +1 cobblestone");
    }

    @Test
    void exhaustedRecoveryReportsOnceWithoutAnotherModelRequest() {
        spendTheIncident();
        postFailedRemedy(3, "facts: +1 cobblestone");
        postFailedRemedy(4, "facts: +1 cobblestone");
        assertEquals(2, gateway.requests.size());
        assertEquals(1, speaker.messages.size());
        assertEquals(
                "friendai.companion.recovery_blocked",
                speaker.messages.getFirst().key());
        assertEquals(
                List.of("target not reachable"), speaker.messages.getFirst().args());
    }

    @Test
    void theConfiguredLimitReportsTheBlockerWithoutAProviderCall() {
        brain.setAgentSettings(() ->
                new AgentSettings(true, AgentSettings.Autonomy.ASSISTIVE, 3, 30, 24_000, 20, PlannerMode.OFF, 2, 0));
        gateway.enqueue(text("I will reach it another way."));
        postBlockedPlan();
        postFailedRemedy(1, "facts: +1 cobblestone");

        assertEquals(1, gateway.requests.size());
        assertFalse(gateway.requests.getFirst().tools().isEmpty());
        assertEquals(List.of("I will reach it another way."), speaker.said);
        assertEquals(1, speaker.messages.size());
        assertEquals(
                "friendai.companion.recovery_blocked",
                speaker.messages.getFirst().key());
        assertEquals(
                List.of("target not reachable"), speaker.messages.getFirst().args());
        assertFalse(brain.isThinking());
    }

    @Test
    void aReportOnlyBlockerUsesTheConfiguredCooldownWithoutSendingARequest() {
        brain.setAgentSettings(() ->
                new AgentSettings(true, AgentSettings.Autonomy.ASSISTIVE, 3, 30, 24_000, 20, PlannerMode.AUTO, 2, 2));
        var waiting = new BrainEvent.PlanBlocked(
                7, "mine stone", 12, "mine_blocks", "waiting for a pickaxe", 5, true, "", Optional.empty(), true);
        brain.post(waiting);
        scheduler.advance(1_999);
        brain.post(waiting);
        assertEquals(1, speaker.messages.size());
        scheduler.advance(1);
        brain.post(waiting);
        assertEquals(2, speaker.messages.size());
        assertEquals(
                "friendai.companion.plan_waiting", speaker.messages.getFirst().key());
        assertEquals(
                List.of(7L, 12L, "waiting for a pickaxe"),
                speaker.messages.getFirst().args());
        assertTrue(gateway.requests.isEmpty());

        gateway.enqueue(text("I will look for a route."));
        postBlockedPlan();
        assertEquals(1, gateway.requests.size(), "waiting notices do not spend the repair budget");
    }

    @Test
    void aTerminalBlockerDiscardsTheInFlightOrderWithoutRequestingAnotherAnswer() {
        var pending = gateway.enqueuePending();
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "find some food", BrainEvent.Source.CHAT));
        var facts =
                new TaskWorkResult(List.of(), TaskWorkResult.NO_LOCAL_REMEDY, "no local food", "wait for a new source");
        brain.post(new BrainEvent.TaskFinished(3, 0, 0, "get_food", false, "no local food", "", Optional.of(facts)));
        pending.complete(calls("I'll fetch more food.", call("try-again", "get_food")));

        assertEquals(1, gateway.requests.size());
        assertEquals(1, speaker.messages.size());
        assertEquals(List.of("no local food"), speaker.messages.getFirst().args());
        assertTrue(speaker.said.isEmpty());
        assertTrue(tools.executed.isEmpty());
        assertFalse(brain.isThinking());
    }

    @Test
    void aSpentIncidentDoesNotRequestOrExecuteAnotherRemedy() {
        gateway.enqueue(text("I will reach it another way."));
        gateway.enqueue(text("That did not work either."));
        gateway.enqueue(calls("[silent]", call("c1", "queue_add")));
        postBlockedPlan();
        postFailedRemedy(1, "facts: +1 cobblestone");
        postFailedRemedy(2, "facts: +1 cobblestone");

        assertEquals(2, gateway.requests.size(), "the provider never receives the spent turn");
        assertTrue(tools.executed.isEmpty(), "the paused turn starts no work");
        assertEquals(1, speaker.messages.size(), "the owner still hears what blocks it");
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
