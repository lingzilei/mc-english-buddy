package dev.friendai.agent.llm;

import dev.friendai.agent.llm.model.Usage;

/** Accounting for one wire attempt. Contains only identifiers and counters, never request or response content. */
public record RequestUsage(
        String provider, String model, String transport, int attempt, long requestBytes, int toolCount, Usage usage) {}
