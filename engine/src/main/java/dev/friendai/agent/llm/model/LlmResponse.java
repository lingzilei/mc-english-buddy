package dev.friendai.agent.llm.model;

import java.util.List;

/** @param text the assistant text, "" if none */
public record LlmResponse(
        String text, List<ToolCall> toolCalls, StopReason stopReason, Usage usage, List<ThinkingBlock> thinking) {
    public LlmResponse(String text, List<ToolCall> toolCalls, StopReason stopReason, Usage usage) {
        this(text, toolCalls, stopReason, usage, List.of());
    }

    public LlmResponse {
        text = text == null ? "" : text;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        thinking = List.copyOf(thinking);
    }
}
