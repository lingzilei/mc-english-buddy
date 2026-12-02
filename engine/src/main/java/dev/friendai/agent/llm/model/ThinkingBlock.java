package dev.friendai.agent.llm.model;

/** An opaque, signed provider block before the given tool-call index, retained only for the tool continuation. */
public record ThinkingBlock(int beforeToolCall, boolean beforeText, String json) {
    @Override
    public String toString() {
        return "ThinkingBlock[beforeToolCall=" + beforeToolCall + "]";
    }
}
