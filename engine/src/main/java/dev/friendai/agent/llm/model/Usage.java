package dev.friendai.agent.llm.model;

/**
 * Provider-reported tokens. Null means the provider did not report a counter. Input includes cached tokens;
 * output includes any billed reasoning tokens. Cache reads, cache writes and reasoning are subsets.
 */
public record Usage(
        Integer inputTokens,
        Integer outputTokens,
        Integer cacheReadTokens,
        Integer cacheWriteTokens,
        Integer reasoningTokens) {
    public Usage(Integer inputTokens, Integer outputTokens, Integer cacheReadTokens, Integer cacheWriteTokens) {
        this(inputTokens, outputTokens, cacheReadTokens, cacheWriteTokens, null);
    }

    public Usage(Integer inputTokens, Integer outputTokens) {
        this(inputTokens, outputTokens, null, null, null);
    }

    /** Adds optional components that the provider exposes outside its base count. */
    public static Integer including(Integer base, Integer... components) {
        if (base == null) return null;
        long total = base;
        for (Integer component : components) {
            if (component != null) total += component;
        }
        return total <= Integer.MAX_VALUE ? (int) total : null;
    }
}
