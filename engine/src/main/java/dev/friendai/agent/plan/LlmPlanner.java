package dev.friendai.agent.plan;

import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.LlmGateway;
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
        var consultation = new Consultation(input, cancelled);
        consultation.attempt(1);
        return consultation.result;
    }

    private final class Consultation {
        private final PlannerInput input;
        private final BooleanSupplier cancelled;
        private final String system;
        private final List<Message> messages;
        private final CompletableFuture<PlanProposal> result = new CompletableFuture<>();
        /** The provider future or retry timer. Handoff and cancellation share this consultation's monitor. */
        private CompletableFuture<?> pending;

        private Consultation(PlannerInput input, BooleanSupplier cancelled) {
            this.input = input;
            this.cancelled = cancelled;
            this.system = redact.apply(PlannerPrompt.system(input));
            this.messages = List.of(Message.user(PlannerPrompt.user(input, redact)));
            result.whenComplete((ignored, error) -> {
                if (result.isCancelled()) cancelPending();
            });
        }

        private synchronized void cancelPending() {
            if (pending != null) pending.cancel(true);
        }

        private void attempt(int number) {
            CompletableFuture<LlmResponse> request;
            try {
                synchronized (this) {
                    if (result.isDone() || cancelledAt(number)) return;
                    request = Objects.requireNonNull(
                            gateway.get().completeJson(system, messages, OUTPUT_MULTIPLIER, telemetry.get()));
                    pending = request;
                }
            } catch (RuntimeException error) {
                transportFailed(error, number);
                return;
            }
            // A deadline on the source future would settle it before cancellation could reach the exchange.
            request.copy().orTimeout(timeoutSec, TimeUnit.SECONDS).whenComplete((response, error) -> {
                Throwable cause = PlanFailure.unwrap(error);
                if (cause instanceof TimeoutException) request.cancel(true);
                if (result.isDone() || cancelledAt(number)) return;
                if (error != null || response == null) {
                    transportFailed(cause == null ? new IllegalStateException() : cause, number);
                    return;
                }
                try {
                    finish(response, number);
                } catch (RuntimeException failure) {
                    transportFailed(failure, number);
                }
            });
        }

        private void finish(LlmResponse response, int number) {
            PlanFailure failure;
            PlannerParser.Parsed parsed = null;
            if (response.stopReason() == StopReason.MAX_TOKENS) {
                failure =
                        new PlanFailure(PlanFailure.Code.TRUNCATED, "reply was cut at the output token limit", number);
            } else {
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
                // A rejected reply is final; only a transient transport fault is re-sent.
                failure = new PlanFailure(failure.code(), cap(redact.apply(failure.detail()), 2000), number);
                giveUp(failure, clean);
            }
        }

        /** The planner only repeats an unanswered exchange. HTTP's own retry policy is separate. */
        private void transportFailed(Throwable error, int number) {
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
                giveUp(failure, "", usage);
                return;
            }
            CompletableFuture<Void> retry = new CompletableFuture<>();
            synchronized (this) {
                if (result.isDone() || cancelledAt(number)) return;
                pending = retry;
            }
            emit(new Event(number, "", failure, "transport-retry"));
            retry.completeOnTimeout(null, TRANSPORT_RETRY_MILLIS * number, TimeUnit.MILLISECONDS)
                    .thenRunAsync(() -> attempt(number + 1));
        }

        private boolean cancelledAt(int number) {
            if (!cancelled.getAsBoolean()) return false;
            giveUp(new PlanFailure(PlanFailure.Code.CANCELLED, "cancelled", number), "");
            return true;
        }

        private void giveUp(PlanFailure failure, String reply) {
            giveUp(failure, reply, null);
        }

        private void giveUp(PlanFailure failure, String reply, Usage usage) {
            emit(new Event(failure.attempt(), reply, failure, "given up", usage));
            result.completeExceptionally(new PlannerException(failure));
        }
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
