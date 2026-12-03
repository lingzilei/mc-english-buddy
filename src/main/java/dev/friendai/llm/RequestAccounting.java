package dev.friendai.llm;

import dev.friendai.agent.llm.RequestAttempt;
import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.llm.RequestUsage;
import dev.friendai.agent.llm.model.Usage;
import java.util.concurrent.atomic.AtomicReference;

/** Pairs the actual HTTP start with its provider counters, including attempts that are retried or cancelled. */
final class RequestAccounting {
    private final RequestTelemetry telemetry;
    private final String provider;
    private final String model;
    private final String transport;
    private final int toolCount;
    private final AtomicReference<RequestAttempt> pending = new AtomicReference<>();
    private volatile boolean settled;

    RequestAccounting(RequestTelemetry telemetry, String provider, String model, String transport, int toolCount) {
        this.telemetry = telemetry;
        this.provider = provider;
        this.model = model;
        this.transport = transport;
        this.toolCount = toolCount;
    }

    RequestTelemetry attempts() {
        return new RequestTelemetry(telemetry.requestId(), telemetry.turn(), telemetry.generation(), attempt -> {
            telemetry.accept(attempt);
            if (RequestAttempt.START.equals(attempt.stage())) pending.set(attempt);
            // A cancellation can settle the caller while a transport retry is handing over the next attempt.
            if (settled || attempt.retry()) reportPending(null);
        });
    }

    void settle(Usage usage) {
        settled = true;
        reportPending(usage);
    }

    private void reportPending(Usage usage) {
        RequestAttempt attempt = pending.getAndSet(null);
        if (attempt == null) return;
        telemetry.reportUsage(new RequestUsage(
                provider, model, transport, attempt.attempt(), attempt.payloadBytes(), toolCount, usage));
    }
}
