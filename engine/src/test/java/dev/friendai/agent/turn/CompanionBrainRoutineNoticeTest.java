package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.Message;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CompanionBrainRoutineNoticeTest {
    @Test
    void identicalIdleGoalChecksDoNotWakeTheModelAgain() {
        UUID owner = new UUID(0, 1);
        FakeGateway gateway = new FakeGateway();
        CompanionBrain brain = new CompanionBrain(
                () -> new Persona("Friend", "A teammate", "en"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                new FakeToolExecutor(),
                () -> "A shelter at Lantern Ridge.",
                new RecordingSpeaker(),
                new ManualScheduler(),
                AccessResolver.of(owner, ignored -> false));
        for (int i = 0; i < 5; i++) {
            gateway.enqueue(FakeGateway.text("[silent]"));
        }
        brain.post(new BrainEvent.GoalTick("Stock the chest", List.of("2 logs missing")));
        brain.post(new BrainEvent.GoalTick("Stock the chest", List.of("2 logs missing")));
        brain.post(new BrainEvent.GoalTick("Stock the chest", List.of("2 logs missing")));
        assertEquals(1, gateway.requests.size());

        brain.post(new BrainEvent.GoalTick("Stock the chest", List.of("1 log missing")));
        brain.post(new BrainEvent.GoalTick("Stock the chest", List.of("1 log missing")));
        assertEquals(2, gateway.requests.size(), "new evidence can wake the goal once");
    }

    @Test
    void routineEventsStayLocalAndOnlyTheirLatestUpdateReachesTheOwnerFollowUp() {
        UUID owner = new UUID(0, 1);
        UUID guest = new UUID(0, 2);
        FakeGateway actions = new FakeGateway();
        FakeGateway dialogue = new FakeGateway();
        CompanionBrain brain = new CompanionBrain(
                () -> new Persona("Friend", "A teammate", "en"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> actions,
                new FakeToolExecutor(),
                () -> "A stone shelter at Lantern Ridge.",
                new RecordingSpeaker(),
                new ManualScheduler(),
                AccessResolver.of(owner, ignored -> false));
        brain.setDialogueGateway(() -> dialogue);
        for (int i = 0; i < 100; i++) {
            brain.post(new BrainEvent.RoutineNotice("Routine block count " + i));
        }
        assertFalse(brain.hasPendingWork());
        assertTrue(actions.requests.isEmpty());
        assertTrue(dialogue.requests.isEmpty());

        dialogue.enqueue(FakeGateway.text("The camp looks good."));
        brain.post(new BrainEvent.PlayerSaid(guest, "Visitor", "Hello!", BrainEvent.Source.CHAT));
        String guestContext = dialogue.requests.getFirst().messages().getLast().text();
        assertFalse(guestContext.contains("Routine block count"));

        dialogue.enqueue(FakeGateway.text("The wall is ready."));
        brain.post(new BrainEvent.PlayerSaid(owner, "Player", "How is my shelter going?", BrainEvent.Source.VOICE));
        String ownerContext = dialogue.requests.getLast().messages().getLast().text();
        assertTrue(ownerContext.contains("[recent game update] Routine block count 99"));
        assertTrue(ownerContext.contains("[Player (owner), by voice]: How is my shelter going?"));
        assertFalse(ownerContext.contains("Routine block count 98"));
        dialogue.enqueue(FakeGateway.text("We were repairing the wall."));
        brain.post(new BrainEvent.PlayerSaid(owner, "Player", "What were we doing?", BrainEvent.Source.VOICE));
        var followUp = dialogue.requests.getLast().messages().stream()
                .map(Message::text)
                .toList();
        assertTrue(followUp.contains("The wall is ready."));
        assertEquals(
                1,
                followUp.stream()
                        .filter(line -> line.contains("[recent game update]"))
                        .count());
        assertTrue(actions.requests.isEmpty());
    }

    @Test
    void anOldConstructionUpdateIsNotPresentedAsCurrent() {
        UUID owner = new UUID(0, 1);
        FakeGateway gateway = new FakeGateway();
        ManualScheduler scheduler = new ManualScheduler();
        CompanionBrain brain = new CompanionBrain(
                () -> new Persona("Friend", "A teammate", "en"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                new FakeToolExecutor(),
                () -> "A stone shelter at Lantern Ridge.",
                new RecordingSpeaker(),
                scheduler,
                AccessResolver.of(owner, ignored -> false));
        brain.post(new BrainEvent.RoutineNotice("The wall is 25 percent finished."));
        scheduler.advance(61_000);
        gateway.enqueue(FakeGateway.text("Let's check the current wall."));
        brain.post(new BrainEvent.PlayerSaid(owner, "Player", "Is the wall done?", BrainEvent.Source.VOICE));
        assertFalse(gateway.requests.getFirst().messages().getLast().text().contains("25 percent"));
    }
}
