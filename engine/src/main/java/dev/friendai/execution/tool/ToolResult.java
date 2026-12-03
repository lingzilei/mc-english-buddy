package dev.friendai.execution.tool;

/**
 * The outcome of a tool call. {@code content} is English and addressed to the LLM.
 * {@code handlesOrder} means work was admitted or the tool itself asked the player for confirmation.
 */
public record ToolResult(String content, boolean error, boolean handlesOrder) {
    public static ToolResult ok(String content) {
        return new ToolResult(content, false, false);
    }

    public static ToolResult accepted(String content) {
        return new ToolResult(content, false, true);
    }

    public static ToolResult error(String content) {
        return new ToolResult(content, true, false);
    }
}
