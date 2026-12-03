package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.testutil.FakeGateway;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class LlmPlannerTest {
    private static final JsonObject SCHEMA =
            JsonParser.parseString("{\"type\":\"object\",\"properties\":{}}").getAsJsonObject();
    private static final String GOOD = "{\"rationale\":\"r\",\"steps\":[{\"tool\":\"jump\"}]}";

    /** A JSON-only gateway that can be scripted with failures before the replies, like a flaky provider. */
    private static final class ScriptedGateway implements LlmGateway {
        final Queue<CompletableFuture<LlmResponse>> queue = new ArrayDeque<>();
        final List<List<Message>> jsonRequests = new ArrayList<>();

        void failNext(Throwable error) {
            queue.add(CompletableFuture.failedFuture(error));
        }

        void enqueue(String json) {
            queue.add(CompletableFuture.completedFuture(FakeGateway.text(json)));
        }

        CompletableFuture<LlmResponse> pending() {
            CompletableFuture<LlmResponse> future = new CompletableFuture<>();
            queue.add(future);
            return future;
        }

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            throw new UnsupportedOperationException("the planner only asks for JSON");
        }

        @Override
        public CompletableFuture<LlmResponse> completeJson(
                String system, List<Message> messages, int outputMultiplier) {
            jsonRequests.add(new ArrayList<>(messages));
            CompletableFuture<LlmResponse> next = queue.poll();
            return next == null
                    ? CompletableFuture.failedFuture(new IllegalStateException("no response queued"))
                    : next;
        }
    }

    private final FakeGateway gateway = new FakeGateway();
    private final LlmPlanner planner = new LlmPlanner(() -> gateway, text -> text, 30, 12, 8192, 49152);

    private static PlannerInput input() {
        Goal goal = new Goal(1, "hop", List.of(), GoalStatus.ACTIVE, 0, 0, List.of(), 0, false);
        return new PlannerInput(
                goal, "w", "t", "", Optional.empty(), List.of(), "", Map.of("jump", SCHEMA), Set.of("jump"));
    }

    @Test
    void validReplyReturnsProposal() throws Exception {
        gateway.enqueue(FakeGateway.text(GOOD));
        PlanProposal proposal = planner.propose(input()).get();
        assertEquals("r", proposal.rationale());
        assertEquals(1, gateway.requests.size());
    }

    @Test
    void requestHasNoToolsAttached() throws Exception {
        gateway.enqueue(FakeGateway.text(GOOD));
        planner.propose(input()).get();
        assertTrue(gateway.requests.get(0).tools().isEmpty());
        assertTrue(gateway.requests.get(0).system().contains("one JSON object"));
    }

    @Test
    void plannerTransportReceivesFreshRequestTelemetryForEachSend() throws Exception {
        var requestIds = new ArrayList<Long>();
        var nextId = new java.util.concurrent.atomic.AtomicLong(40L);
        LlmGateway provider = new LlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<dev.friendai.agent.llm.model.ToolSpec> tools) {
                return CompletableFuture.completedFuture(FakeGateway.text(GOOD));
            }

            @Override
            public CompletableFuture<LlmResponse> completeJson(
                    String system,
                    List<Message> messages,
                    int outputMultiplier,
                    dev.friendai.agent.llm.RequestTelemetry telemetry) {
                requestIds.add(telemetry.requestId());
                return requestIds.size() == 1
                        ? CompletableFuture.failedFuture(new LlmException(LlmErrorKind.TIMEOUT, "fixture timeout"))
                        : complete(system, messages, List.of());
            }
        };
        var metered = new LlmPlanner(
                () -> provider,
                text -> text,
                5,
                12,
                8192,
                49152,
                2,
                event -> {},
                () -> new dev.friendai.agent.llm.RequestTelemetry(nextId.incrementAndGet(), 4L, 1, null));

        assertEquals("r", metered.propose(input()).get(5, TimeUnit.SECONDS).rationale());
        assertEquals(List.of(41L, 42L), requestIds);
    }

    @Test
    void aRejectedReplyIsNotRequestedASecondTime() {
        gateway.enqueue(FakeGateway.text("{\"steps\": []}"));
        ExecutionException e = assertThrows(
                ExecutionException.class, () -> planner.propose(input()).get());
        assertTrue(e.getCause() instanceof PlannerException, String.valueOf(e.getCause()));
        assertEquals(1, gateway.requests.size(), "a rejected reply is not re-sent");
    }

    @Test
    void gatewayFailurePropagatesWithoutDetails() {
        gateway.enqueueFailure(new IllegalStateException("401 key sk-secret-1"));
        ExecutionException e = assertThrows(
                ExecutionException.class, () -> planner.propose(input()).get());
        assertTrue(e.getCause() instanceof PlannerException);
        assertTrue(!e.getCause().getMessage().contains("sk-secret-1"), "the message must not echo gateway details");
    }

    @Test
    void aThrowingGatewayIsAFailureNotACrash() {
        LlmPlanner broken = new LlmPlanner(
                () -> {
                    throw new IllegalStateException("no gateway");
                },
                text -> text,
                30,
                12,
                8192,
                49152);
        ExecutionException e = assertThrows(
                ExecutionException.class, () -> broken.propose(input()).get());
        assertTrue(e.getCause() instanceof PlannerException);
    }

    @Test
    void aReplyThatNeverArrivesTimesOut() {
        CompletableFuture<?> pending = gateway.enqueuePending();
        LlmPlanner quick = new LlmPlanner(() -> gateway, text -> text, 1, 12, 8192, 49152, 1, event -> {});
        ExecutionException e = assertThrows(
                ExecutionException.class, () -> quick.propose(input()).get());
        assertTrue(e.getCause() instanceof PlannerException, String.valueOf(e.getCause()));
        assertEquals(
                PlanFailure.Code.TIMEOUT,
                ((PlannerException) e.getCause()).failure().code(),
                "a passed deadline is its own failure, not an unreachable provider");
        assertTrue(pending.isDone(), "the deadline settles the abandoned call");
    }

    @Test
    void aCallThatOutlivesThePlannerDeadlineIsRetried() throws Exception {
        ScriptedGateway slow = new ScriptedGateway();
        CompletableFuture<LlmResponse> abandoned = slow.pending();
        slow.enqueue(GOOD);
        List<LlmPlanner.Event> events = new ArrayList<>();
        AtomicInteger sends = new AtomicInteger();
        AtomicBoolean previousWasCancelled = new AtomicBoolean();
        LlmPlanner retrying = new LlmPlanner(
                () -> {
                    if (sends.getAndIncrement() == 1) previousWasCancelled.set(abandoned.isCancelled());
                    return slow;
                },
                text -> text,
                1,
                12,
                8192,
                49152,
                2,
                events::add);

        PlanProposal proposal = retrying.propose(input()).get(5, TimeUnit.SECONDS);

        assertEquals("r", proposal.rationale());
        assertEquals(2, slow.jsonRequests.size(), "a passed deadline is sent once more");
        assertTrue(abandoned.isDone(), "the deadline settles the abandoned request");
        assertTrue(previousWasCancelled.get(), "the old provider request was cancelled before the next send");
        assertEquals(PlanFailure.Code.TIMEOUT, events.getFirst().failure().code());
        assertEquals("transport-retry", events.getFirst().disposition());
    }

    @Test
    void aRetryableTransportFailureRetriesTheSameRequest() throws Exception {
        ScriptedGateway flaky = new ScriptedGateway();
        flaky.failNext(new LlmException(LlmErrorKind.TIMEOUT, "timed out"));
        flaky.enqueue(GOOD);
        List<LlmPlanner.Event> events = new ArrayList<>();
        LlmPlanner retrying = new LlmPlanner(() -> flaky, text -> text, 30, 12, 8192, 49152, 2, events::add);

        PlanProposal proposal = retrying.propose(input()).get(5, TimeUnit.SECONDS);

        assertEquals("r", proposal.rationale());
        assertEquals(2, flaky.jsonRequests.size(), "the failed request is sent once more");
        assertEquals(
                flaky.jsonRequests.get(0).size(),
                flaky.jsonRequests.get(1).size(),
                "a transport retry repeats the request instead of adding a repair turn");
        assertEquals(
                1,
                events.stream()
                        .filter(event -> "transport-retry".equals(event.disposition()))
                        .count());
    }

    @Test
    void theConfiguredAttemptsBoundEveryRetryableTransportFault() throws Exception {
        ScriptedGateway flaky = new ScriptedGateway();
        flaky.failNext(new LlmException(LlmErrorKind.TIMEOUT, "timed out"));
        flaky.failNext(new LlmException(LlmErrorKind.TIMEOUT, "timed out"));
        flaky.enqueue(GOOD);
        LlmPlanner retrying = new LlmPlanner(() -> flaky, text -> text, 30, 12, 8192, 49152, 3, event -> {});

        PlanProposal proposal = retrying.propose(input()).get(5, TimeUnit.SECONDS);

        assertEquals("r", proposal.rationale());
        assertEquals(3, flaky.jsonRequests.size(), "two re-sends fit the three configured attempts");
    }

    @Test
    void anAuthFailureIsNotRetried() {
        ScriptedGateway flaky = new ScriptedGateway();
        flaky.failNext(new LlmException(LlmErrorKind.AUTH, "bad key"));
        LlmPlanner retrying = new LlmPlanner(() -> flaky, text -> text, 30, 12, 8192, 49152);

        ExecutionException error = assertThrows(
                ExecutionException.class, () -> retrying.propose(input()).get(5, TimeUnit.SECONDS));

        assertTrue(error.getCause() instanceof PlannerException, String.valueOf(error.getCause()));
        assertEquals(1, flaky.jsonRequests.size(), "an auth failure is the answer, not a transient fault");
    }

    @Test
    void aCancelledTurnSchedulesNoFurtherAttempt() {
        ScriptedGateway flaky = new ScriptedGateway();
        flaky.failNext(new LlmException(LlmErrorKind.TIMEOUT, "timed out"));
        flaky.enqueue(GOOD);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        LlmPlanner retrying = new LlmPlanner(() -> flaky, text -> text, 30, 12, 8192, 49152);

        CompletableFuture<PlanProposal> future = retrying.propose(input(), cancelled::get);
        cancelled.set(true);

        ExecutionException error = assertThrows(ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
        assertTrue(error.getCause() instanceof PlannerException, String.valueOf(error.getCause()));
        assertEquals(1, flaky.jsonRequests.size(), "a stopped turn sends nothing more");
    }

    @Test
    void cancellingAProposalWhileAPlannerRetryIsWaitingSendsNothingMore() {
        ScriptedGateway flaky = new ScriptedGateway();
        flaky.failNext(new LlmException(LlmErrorKind.TIMEOUT, "timed out"));
        CompletableFuture<Void> retried = new CompletableFuture<>();
        AtomicInteger sends = new AtomicInteger();
        LlmPlanner retrying = new LlmPlanner(
                () -> {
                    if (sends.getAndIncrement() != 0) retried.complete(null);
                    return flaky;
                },
                text -> text,
                30,
                12,
                8192,
                49152);

        var proposal = retrying.propose(input());
        proposal.cancel(true);

        assertThrows(java.util.concurrent.TimeoutException.class, () -> retried.get(1, TimeUnit.SECONDS));
    }

    @Test
    void aTurnCancelledBeforeTheFirstSendAsksForNothing() {
        ScriptedGateway idle = new ScriptedGateway();
        LlmPlanner repairing = new LlmPlanner(() -> idle, text -> text, 30, 12, 8192, 49152);

        ExecutionException error = assertThrows(
                ExecutionException.class,
                () -> repairing.propose(input(), () -> true).get(5, TimeUnit.SECONDS));

        assertTrue(error.getCause() instanceof PlannerException, String.valueOf(error.getCause()));
        assertEquals(0, idle.jsonRequests.size(), "a stopped turn sends nothing");
    }

    @Test
    void cancellingTheProposalCancelsTheActiveProviderRequest() {
        var request = gateway.enqueuePending();
        var proposal = planner.propose(input());
        proposal.cancel(true);
        assertTrue(request.isCancelled(), "cancel must reach the provider request");
    }

    @Test
    void aHttpErrorAlreadyAnsweredThePlannerAndIsNotRetriedAgain() {
        var rejected = new ScriptedGateway();
        rejected.failNext(new LlmException(LlmErrorKind.SERVER, "unavailable", 503));
        rejected.enqueue(GOOD);
        var retrying = new LlmPlanner(() -> rejected, text -> text, 1, 12, 8192, 49152);
        assertThrows(ExecutionException.class, () -> retrying.propose(input()).get(5, TimeUnit.SECONDS));
        assertEquals(1, rejected.jsonRequests.size());
    }

    @Test
    void exposesKnownProviderUsageEvenWhenPlanningFails() {
        var rejected = new ScriptedGateway();
        var paid = new dev.friendai.agent.llm.model.Usage(10, 8192);
        rejected.failNext(new LlmException(LlmErrorKind.PARSE, "thinking exhausted the budget", -1, paid));
        List<LlmPlanner.Event> events = new ArrayList<>();
        var planner = new LlmPlanner(() -> rejected, text -> text, 1, 12, 8192, 49152, 2, events::add);
        assertThrows(ExecutionException.class, () -> planner.propose(input()).get(5, TimeUnit.SECONDS));
        assertEquals(1, events.size());
        assertEquals(paid, events.getFirst().usage());
    }
}
