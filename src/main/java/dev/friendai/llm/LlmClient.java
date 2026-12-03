package dev.friendai.llm;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.RequestAttempt;
import dev.friendai.agent.llm.RequestTelemetry;
import dev.friendai.agent.llm.StreamingHttpTransport;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmRequest;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.llm.protocol.ProtocolSupport;
import dev.friendai.agent.llm.protocol.StreamingProtocol;
import dev.friendai.agent.llm.provider.ContextWindows;
import dev.friendai.agent.llm.provider.LlmProfile;
import dev.friendai.agent.llm.provider.ProviderRegistry;
import dev.friendai.agent.llm.provider.Route;
import dev.friendai.agent.llm.stream.SseFrames;
import dev.friendai.agent.llm.stream.StreamAssembly;
import dev.friendai.agent.llm.stream.StreamDelta;
import dev.friendai.agent.llm.stream.StreamingLlmGateway;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.foundation.text.UserMessage;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** The configured LLM: resolves the route for the profile and sends requests through it. */
public final class LlmClient implements LlmGateway, StreamingLlmGateway {
    private final ProviderRegistry registry;
    private final LlmProfile profile;
    /** Null when the caller did not build a streaming transport; the ordinary path is then used unchanged. */
    private final StreamingHttpTransport streaming;

    /** The time one request may spend in total, stream and fallback together; null lets each call keep its own. */
    private final java.time.Duration requestBudget;

    public LlmClient(ProviderRegistry registry, LlmProfile profile) {
        this(registry, profile, null);
    }

    public LlmClient(ProviderRegistry registry, LlmProfile profile, StreamingHttpTransport streaming) {
        this(registry, profile, streaming, null);
    }

    public LlmClient(
            ProviderRegistry registry,
            LlmProfile profile,
            StreamingHttpTransport streaming,
            java.time.Duration requestBudget) {
        this.registry = registry;
        this.profile = profile;
        this.streaming = streaming;
        this.requestBudget = requestBudget;
    }

    @Override
    public int contextTokens() {
        return ContextWindows.forModel(profile.provider(), profile.model());
    }

    @Override
    public int maxOutputTokens() {
        return profile.maxTokens();
    }

    @Override
    public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
        return complete(system, messages, tools, false, profile.maxTokens(), RequestTelemetry.NONE);
    }

    @Override
    public CompletableFuture<LlmResponse> complete(
            dev.friendai.agent.llm.model.SystemPrompt system, List<Message> messages, List<ToolSpec> tools) {
        return complete(system, messages, tools, false, profile.maxTokens(), RequestTelemetry.NONE);
    }

    @Override
    public CompletableFuture<LlmResponse> complete(
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            RequestTelemetry telemetry) {
        return complete(system, messages, tools, false, profile.maxTokens(), telemetry);
    }

    @Override
    public CompletableFuture<LlmResponse> completeJson(String system, List<Message> messages, int outputMultiplier) {
        return complete(
                system,
                messages,
                List.of(),
                true,
                multipliedMaxTokens(profile.maxTokens(), outputMultiplier),
                RequestTelemetry.NONE);
    }

    @Override
    public CompletableFuture<LlmResponse> complete(
            String system, List<Message> messages, List<ToolSpec> tools, RequestTelemetry telemetry) {
        return complete(system, messages, tools, false, profile.maxTokens(), telemetry);
    }

    @Override
    public CompletableFuture<LlmResponse> completeJson(
            String system, List<Message> messages, int outputMultiplier, RequestTelemetry telemetry) {
        return complete(
                system,
                messages,
                List.of(),
                true,
                multipliedMaxTokens(profile.maxTokens(), outputMultiplier),
                telemetry);
    }

    @Override
    public CompletableFuture<LlmResponse> completeStreaming(
            String system,
            List<Message> messages,
            List<ToolSpec> tools,
            java.util.function.Consumer<StreamDelta> onDelta) {
        return completeStreaming(system, messages, tools, onDelta, RequestTelemetry.NONE);
    }

    @Override
    public CompletableFuture<LlmResponse> completeStreaming(
            String system,
            List<Message> messages,
            List<ToolSpec> tools,
            java.util.function.Consumer<StreamDelta> onDelta,
            RequestTelemetry telemetry) {
        return completeStreaming(
                dev.friendai.agent.llm.model.SystemPrompt.of(system), messages, tools, onDelta, telemetry);
    }

    @Override
    public CompletableFuture<LlmResponse> completeStreaming(
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            java.util.function.Consumer<StreamDelta> onDelta,
            RequestTelemetry telemetry) {
        try {
            Route route = registry.resolve(profile);
            if (!(streaming != null && route.protocol() instanceof StreamingProtocol protocol)) {
                return complete(system, messages, tools, false, profile.maxTokens(), telemetry);
            }
            LlmRequest request = new LlmRequest(
                    profile.model(),
                    system,
                    messages,
                    tools,
                    profile.temperature(),
                    profile.maxTokens(),
                    false,
                    telemetry == null ? RequestTelemetry.NONE : telemetry,
                    profile.reasoningEffort());
            SseFrames frames = new SseFrames();
            CompletableFuture<LlmResponse> result = new CompletableFuture<>();
            AtomicBoolean streamFinished = new AtomicBoolean();
            StreamAssembly assembly = new StreamAssembly(delta -> {
                if (!result.isDone() && !streamFinished.get() && onDelta != null) onDelta.accept(delta);
            });
            var accounting = new RequestAccounting(
                    request.telemetry(),
                    profile.provider(),
                    profile.model(),
                    "stream",
                    request.tools().size());
            RequestTelemetry observation = accounting.attempts();
            long started = System.nanoTime();
            var attemptStarted = new java.util.concurrent.atomic.AtomicLong(started);
            // A deadline can end the transport on a different thread while a provider frame is being decoded.
            RequestTelemetry streamTelemetry = new RequestTelemetry(
                    observation.requestId(), observation.turn(), observation.generation(), attempt -> {
                        synchronized (streamFinished) {
                            if (RequestAttempt.START.equals(attempt.stage())) attemptStarted.set(System.nanoTime());
                            if (RequestAttempt.FINISH.equals(attempt.stage())) streamFinished.set(true);
                            if (!RequestAttempt.FIRST_DELTA.equals(attempt.stage()) || !streamFinished.get()) {
                                observation.accept(attempt);
                            }
                        }
                    });
            // The ordinary request a refused stream falls back to, so cancelling the caller cancels it too.
            java.util.concurrent.atomic.AtomicReference<CompletableFuture<LlmResponse>> fallback =
                    new java.util.concurrent.atomic.AtomicReference<>();
            CompletableFuture<Void> body = streaming.postStream(
                    ProtocolSupport.uri(route.endpoint(), protocol.streamingPath()),
                    ProtocolSupport.headers(route.endpoint()),
                    protocol.streamingBody(request),
                    bytes -> {
                        for (SseFrames.Frame frame : frames.feed(bytes)) {
                            if (result.isDone()) return;
                            boolean hadContent = assembly.started();
                            protocol.onFrame(frame, assembly);
                            if (!hadContent && assembly.started()) {
                                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - attemptStarted.get());
                                streamTelemetry.accept(
                                        new RequestAttempt(1, RequestAttempt.FIRST_DELTA, 0, "", elapsed, 0L, 0L));
                            }
                        }
                    },
                    streamTelemetry);
            body.whenComplete((ignored, error) -> {
                try {
                    // A stop wins over every late frame, including the one that refills the assembled response.
                    if (result.isDone()) return;
                    Throwable failure = error instanceof CompletionException wrapped ? wrapped.getCause() : error;
                    if (failure instanceof LlmException llm && llm.kind() == LlmErrorKind.TIMEOUT) {
                        result.completeExceptionally(llm);
                        return;
                    }
                    for (SseFrames.Frame frame : frames.finish()) {
                        protocol.onFrame(frame, assembly);
                    }
                    accounting.settle(assembly.usage());
                    if (assembly.started() && assembly.terminal()) {
                        // The assembled response is authoritative; deltas only told the turn what to say early.
                        if (onDelta != null) onDelta.accept(new StreamDelta.Done());
                        result.complete(assembly.response());
                        return;
                    }
                    if (!assembly.started()) {
                        // Nothing usable streamed: one ordinary request, exactly as a non-streaming profile does,
                        // but only while the request's own budget still has room for it.
                        if (requestBudget != null && System.nanoTime() - started >= requestBudget.toNanos()) {
                            result.completeExceptionally(new TimeoutException());
                            return;
                        }
                        fallback(system, messages, tools, telemetry, result, fallback);
                        return;
                    }
                    // Something streamed but the provider never closed the reply: a partial answer is not an answer.
                    result.completeExceptionally(new LlmException(
                            LlmErrorKind.PARSE, "the streamed reply ended before the provider finished it"));
                } catch (RuntimeException broken) {
                    // A faulty terminal frame or a throwing delta consumer must still settle the caller's future.
                    result.completeExceptionally(broken);
                } finally {
                    accounting.settle(assembly.usage());
                }
            });
            result.whenComplete((response, error) -> {
                if (result.isCancelled() || error instanceof TimeoutException) {
                    body.cancel(true);
                    CompletableFuture<LlmResponse> active = fallback.get();
                    if (active != null) active.cancel(true);
                }
            });
            if (requestBudget != null) {
                result.orTimeout(
                        Math.max(0L, requestBudget.toNanos() - (System.nanoTime() - started)), TimeUnit.NANOSECONDS);
            }
            return result;
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** One ordinary request when the stream carried nothing usable; the caller's cancel reaches it. */
    private void fallback(
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            RequestTelemetry telemetry,
            CompletableFuture<LlmResponse> result,
            java.util.concurrent.atomic.AtomicReference<CompletableFuture<LlmResponse>> active) {
        if (result.isDone()) return;
        CompletableFuture<LlmResponse> request =
                complete(system, messages, tools, false, profile.maxTokens(), telemetry);
        active.set(request);
        if (result.isDone()) {
            // The fallback must not outlive a stop or deadline racing the hand-over.
            request.cancel(true);
            return;
        }
        request.whenComplete((response, error) -> {
            if (error != null) result.completeExceptionally(error);
            else result.complete(response);
        });
    }

    private CompletableFuture<LlmResponse> complete(
            String system,
            List<Message> messages,
            List<ToolSpec> tools,
            boolean jsonObject,
            int maxTokens,
            RequestTelemetry telemetry) {
        return complete(
                dev.friendai.agent.llm.model.SystemPrompt.of(system),
                messages,
                tools,
                jsonObject,
                maxTokens,
                telemetry);
    }

    private CompletableFuture<LlmResponse> complete(
            dev.friendai.agent.llm.model.SystemPrompt system,
            List<Message> messages,
            List<ToolSpec> tools,
            boolean jsonObject,
            int maxTokens,
            RequestTelemetry telemetry) {
        var accounting = new RequestAccounting(
                telemetry == null ? RequestTelemetry.NONE : telemetry,
                profile.provider(),
                profile.model(),
                "json",
                tools == null ? 0 : tools.size());
        try {
            Route route = registry.resolve(profile);
            LlmRequest request = new LlmRequest(
                    profile.model(),
                    system,
                    messages,
                    tools,
                    profile.temperature(),
                    maxTokens,
                    jsonObject,
                    accounting.attempts(),
                    profile.reasoningEffort());
            var exchange = route.protocol().complete(route.endpoint(), request);
            exchange.whenComplete(
                    (response, error) -> accounting.settle(response == null ? failureUsage(error) : response.usage()));
            return exchange;
        } catch (RuntimeException e) {
            accounting.settle(failureUsage(e));
            return CompletableFuture.failedFuture(e);
        }
    }

    private static Usage failureUsage(Throwable error) {
        Throwable cause = error instanceof CompletionException wrapped ? wrapped.getCause() : error;
        return cause instanceof LlmException llm ? llm.usage() : null;
    }

    private static int multipliedMaxTokens(int maxTokens, int multiplier) {
        long product = (long) Math.max(0, maxTokens) * Math.max(1, multiplier);
        return (int) Math.min(Integer.MAX_VALUE, product);
    }

    public CompletableFuture<List<String>> listModels() {
        try {
            Route route = registry.resolveModels(profile);
            return route.protocol().listModels(route.endpoint());
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** Sends one request with a single tool and reports whether the model called it. */
    public CompletableFuture<UserMessage> testConnection() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        ToolSpec ping = new ToolSpec("ping", "Connectivity check. Call this tool.", schema);
        return complete(
                        "You are a connectivity test. Call the ping tool.",
                        List.of(Message.user("ping")),
                        List.of(ping),
                        false,
                        profile.maxTokens(),
                        RequestTelemetry.NONE)
                .thenApply(r -> r.toolCalls().isEmpty()
                        ? UserMessage.of("friendai.config.test.ok_text")
                        : UserMessage.of("friendai.config.test.ok_tools"));
    }
}
