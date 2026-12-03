package dev.friendai.agent.plan;

import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.foundation.concurrent.CancelLink;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Drafts a bounded plan in one provider request. A rejected reply is final; only a transient transport fault or the
 * planner's own deadline is re-sent. No tools execute on this worker thread.
 */
public final class LlmPlanner implements Planner {
    public record Event(int attempt, String reply, PlanFailure failure, String disposition, Usage usage) {
        Event(int attempt, String reply, PlanFailure failure, String disposition) {
            this(attempt, reply, failure, disposition, null);
        }
    }

    /**
     * The pause before the next send of a transient provider fault: the configured attempts bound the transport
     * re-sends, and the model can always carry on without a plan.
     */
    private static final long TRANSPORT_RETRY_MILLIS = 250L;

    /** The normal output room; the planner never asks for a larger one. */
    private static final int OUTPUT_MULTIPLIER = 1;

    private final Supplier<LlmGateway> gateway;
    private final UnaryOperator<String> redact;
    private final int timeoutSec, maxSteps, maxArgs, maxTotal, attempts;
    private final Consumer<Event> observer;
    private final Supplier<RequestTelemetry> telemetry;

    public LlmPlanner(
            Supplier<LlmGateway> gateway,
            UnaryOperator<String> redact,
            int timeoutSec,
            int maxSteps,
            int maxArgs,
            int maxTotal) {
        this(gateway, redact, timeoutSec, maxSteps, maxArgs, maxTotal, 2, event -> {});
    }

    public LlmPlanner(
            Supplier<LlmGateway> gateway,
            UnaryOperator<String> redact,
            int timeoutSec,
            int maxSteps,
            int maxArgs,
            int maxTotal,
            int attempts,
            Consumer<Event> observer) {
        this(gateway, redact, timeoutSec, maxSteps, maxArgs, maxTotal, attempts, observer, () -> RequestTelemetry.NONE);
    }

    public LlmPlanner(
            Supplier<LlmGateway> gateway,
            UnaryOperator<String> redact,
            int timeoutSec,
            int maxSteps,
            int maxArgs,
            int maxTotal,
            int attempts,
            Consumer<Event> observer,
            Supplier<RequestTelemetry> telemetry) {
        this.gateway = gateway;
        this.redact = redact;
        this.timeoutSec = timeoutSec;
        this.maxSteps = maxSteps;
        this.maxArgs = maxArgs;
        this.maxTotal = maxTotal;
        this.attempts = Math.clamp(attempts, 1, 4);
        this.observer = observer;
        this.telemetry = telemetry;
    }

    @Override
    public CompletableFuture<PlanProposal> propose(PlannerInput input) {
        return propose(input, () -> false);
    }

    @Override
    public CompletableFuture<PlanProposal> propose(PlannerInput input, BooleanSupplier cancelled) {
        CompletableFuture<PlanProposal> result = new CompletableFuture<>();
        attempt(
                input,
                redact.apply(PlannerPrompt.system(input)),
                List.of(Message.user(PlannerPrompt.user(input, redact))),
                1,
                cancelled,
                result);
        return result;
    }

    private void attempt(
            PlannerInput input,
            String system,
            List<Message> messages,
            int number,
            BooleanSupplier cancelled,
            CompletableFuture<PlanProposal> result) {
        if (result.isDone()) return;
        if (cancelled.getAsBoolean()) {
            giveUp(result, new PlanFailure(PlanFailure.Code.CANCELLED, "cancelled", number));
            return;
        }
        CompletableFuture<LlmResponse> request;
        try {
            request = Objects.requireNonNull(
                    gateway.get().completeJson(system, messages, OUTPUT_MULTIPLIER, telemetry.get()));
        } catch (RuntimeException error) {
            transportFailed(error, input, system, messages, number, cancelled, result);
            return;
        }
        CancelLink.link(result, request);
        // Time out a separate view so the original remains cancellable all the way down to HTTP.
        request.copy().orTimeout(timeoutSec, TimeUnit.SECONDS).whenComplete((response, error) -> {
            Throwable cause = error == null ? null : PlanFailure.unwrap(error);
            if (cause instanceof TimeoutException) request.cancel(true);
            if (result.isDone()) return;
            if (cancelled.getAsBoolean()) {
                giveUp(result, new PlanFailure(PlanFailure.Code.CANCELLED, "cancelled", number));
                return;
            }
            if (error != null || response == null) {
                transportFailed(
                        cause == null ? new IllegalStateException() : cause,
                        input,
                        system,
                        messages,
                        number,
                        cancelled,
                        result);
                return;
            }
            try {
                finish(input, number, response, result);
            } catch (RuntimeException failure) {
                transportFailed(failure, input, system, messages, number, cancelled, result);
            }
        });
    }

    private void finish(PlannerInput input, int number, LlmResponse response, CompletableFuture<PlanProposal> result) {
        PlanFailure failure;
        PlannerParser.Parsed parsed = null;
        if (response.stopReason() == StopReason.MAX_TOKENS)
            failure = new PlanFailure(PlanFailure.Code.TRUNCATED, "reply was cut at the output token limit", number);
        else {
            parsed = PlannerParser.parse(
                    response.text(),
                    input.schemas(),
                    input.normalizers(),
                    input.allTools(),
                    maxSteps,
                    maxArgs,
                    maxTotal,
                    input.shape());
            failure = parsed.ok() ? null : parsed.failure().atAttempt(number);
        }
        String clean = cap(redact.apply(response.text()), 8192);
        if (failure == null) {
            emit(new Event(number, clean, null, "validated"));
            result.complete(parsed.proposal().orElseThrow());
        } else {
            failure = new PlanFailure(failure.code(), cap(redact.apply(failure.detail()), 2000), number);
            emit(new Event(number, clean, failure, "given up"));
            result.completeExceptionally(new PlannerException(failure));
        }
    }

    /** The planner only repeats an unanswered exchange. HTTP's own retry policy is separate. */
    private void transportFailed(
            Throwable error,
            PlannerInput input,
            String system,
            List<Message> messages,
            int number,
            BooleanSupplier cancelled,
            CompletableFuture<PlanProposal> result) {
        Throwable cause = PlanFailure.unwrap(error);
        boolean timedOut = cause instanceof TimeoutException;
        var failure = new PlanFailure(
                timedOut ? PlanFailure.Code.TIMEOUT : PlanFailure.Code.REQUEST_FAILED,
                cause.getClass().getSimpleName(),
                number);
        boolean unanswered = timedOut
                || (cause instanceof LlmException llm
                        && llm.httpStatus() < 0
                        && llm.kind().retryable());
        if (!unanswered || number >= attempts) {
            Usage usage = cause instanceof LlmException llm ? llm.usage() : null;
            emit(new Event(number, "", failure, "given up", usage));
            result.completeExceptionally(new PlannerException(failure));
            return;
        }
        if (cancelled.getAsBoolean()) {
            giveUp(result, new PlanFailure(PlanFailure.Code.CANCELLED, "cancelled", number));
            return;
        }
        emit(new Event(number, "", failure, "transport-retry"));
        CompletableFuture.delayedExecutor(TRANSPORT_RETRY_MILLIS * number, TimeUnit.MILLISECONDS)
                .execute(() -> attempt(input, system, messages, number + 1, cancelled, result));
    }

    private void giveUp(CompletableFuture<PlanProposal> result, PlanFailure failure) {
        emit(new Event(failure.attempt(), "", failure, "given up"));
        result.completeExceptionally(new PlannerException(failure));
    }

    private void emit(Event event) {
        // Diagnostics must never change whether a valid plan can be used.
        try {
            observer.accept(event);
        } catch (RuntimeException ignored) {
        }
    }

    private static String cap(String text, int limit) {
        return text.length() > limit ? text.substring(0, limit) + "…" : text;
    }
}
